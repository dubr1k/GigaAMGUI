// JNI bridge for local content descriptors. No paths, subprocesses or URL protocols.
#include <jni.h>
#include <errno.h>
#include <poll.h>
#include <unistd.h>
#include <sys/stat.h>
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libswresample/swresample.h>

#define BLOCK 8192
#define RATE 16000
#define NO_TRACK (-2)

typedef struct {
    JNIEnv *env;
    jobject sink;
    jmethodID append;
    SwrContext *swr;
    AVChannelLayout layout;
    int rate, format;
    float samples[BLOCK];
} Output;

static int read_fd(void *opaque, uint8_t *buf, int length) {
    // Bound a stalled pipe from a document provider. Regular files are immediately ready.
    struct pollfd input = {.fd = *(int *)opaque, .events = POLLIN};
    int ready;
    do { ready = poll(&input, 1, 15000); } while (ready < 0 && errno == EINTR);
    if (!ready) return AVERROR(ETIMEDOUT);
    if (ready < 0) return AVERROR(errno);
    ssize_t n;
    do { n = read(*(int *)opaque, buf, length); } while (n < 0 && errno == EINTR);
    if (n < 0) return AVERROR(errno);
    return n ? (int)n : AVERROR_EOF;
}

static int64_t seek_fd(void *opaque, int64_t offset, int mode) {
    int fd = *(int *)opaque;
    mode &= ~AVSEEK_FORCE;
    if (mode == AVSEEK_SIZE) {
        struct stat st;
        return fstat(fd, &st) == 0 && S_ISREG(st.st_mode) ? st.st_size : AVERROR(ENOSYS);
    }
    off_t pos = lseek(fd, offset, mode);
    return pos < 0 ? AVERROR(errno) : pos;
}

// Drain delayed samples on format changes and at EOF. Never accumulate a track in JNI.
static int convert(Output *o, AVFrame *frame) {
    if (frame) {
        if (frame->sample_rate < 1000 || frame->sample_rate > 768000 ||
            frame->ch_layout.nb_channels < 1 || frame->ch_layout.nb_channels > 64) return -1;
        if (!o->swr || o->rate != frame->sample_rate || o->format != frame->format ||
            av_channel_layout_compare(&o->layout, &frame->ch_layout)) {
            if (o->swr && convert(o, NULL) < 0) return -1;
            swr_free(&o->swr);
            av_channel_layout_uninit(&o->layout);
            if (av_channel_layout_copy(&o->layout, &frame->ch_layout) < 0) return -1;
            o->rate = frame->sample_rate;
            o->format = frame->format;
            AVChannelLayout mono = AV_CHANNEL_LAYOUT_MONO;
            if (swr_alloc_set_opts2(&o->swr, &mono, AV_SAMPLE_FMT_FLT, RATE,
                    &o->layout, o->format, o->rate, 0, NULL) < 0 || swr_init(o->swr) < 0) return -1;
        }
    }
    if (!o->swr) return 0;
    JNIEnv *env = o->env;
    uint8_t *dst = (uint8_t *)o->samples;
    const uint8_t **src = frame ? (const uint8_t **)frame->extended_data : NULL;
    int count = frame ? frame->nb_samples : 0;
    for (;;) {
        int n = swr_convert(o->swr, &dst, BLOCK, src, count);
        if (n <= 0) return n;
        jfloatArray data = (*env)->NewFloatArray(env, n);
        if (!data) return -1;
        (*env)->SetFloatArrayRegion(env, data, 0, n, o->samples);
        if (!(*env)->ExceptionCheck(env)) (*env)->CallVoidMethod(env, o->sink, o->append, data, 1, RATE);
        (*env)->DeleteLocalRef(env, data);
        if ((*env)->ExceptionCheck(env)) return -1;
        if (frame && n < BLOCK) return 0;
        // Non-null input with zero length consumes buffered output without flushing the filter.
        count = 0;
    }
}

static int decode_internal(
        JNIEnv *env, jint descriptor, jint track, jobject sink, jint *selected_audio_track) {
    int status = -1, fd = descriptor;
    if (selected_audio_track) *selected_audio_track = 0;
    Output o = {.env = env, .sink = sink};
    jclass cls = (*env)->GetObjectClass(env, sink);
    if (!cls) return -1;
    o.append = (*env)->GetMethodID(env, cls, "append", "([FII)V");
    if (!o.append) return -1;
    AVFormatContext *fmt = avformat_alloc_context();
    AVCodecContext *ctx = NULL;
    AVPacket *pkt = av_packet_alloc();
    AVFrame *frame = av_frame_alloc();
    AVIOContext *io = NULL;
    uint8_t *buffer = av_malloc(32768);
    if (!buffer) goto done;
    io = avio_alloc_context(buffer, 32768, 0, &fd, read_fd, NULL,
            lseek(fd, 0, SEEK_CUR) < 0 ? NULL : seek_fd);
    if (!io) { av_free(buffer); goto done; }
    if (!fmt || !pkt || !frame) goto done;
    fmt->pb = io;
    fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    fmt->max_streams = 128;
    fmt->probesize = 4 * 1024 * 1024;
    fmt->max_analyze_duration = 5 * AV_TIME_BASE;
    if (avformat_open_input(&fmt, NULL, NULL, NULL) < 0 || avformat_find_stream_info(fmt, NULL) < 0) goto done;
    int index = -1;
    int requested = track;
    if (!requested) {
        // Supplying decoder_ret excludes streams unsupported by our limited build.
        const AVCodec *supported = NULL;
        index = av_find_best_stream(fmt, AVMEDIA_TYPE_AUDIO, -1, -1, &supported, 0);
        if (index == AVERROR_DECODER_NOT_FOUND) goto done;
    } else {
        int remaining = requested;
        for (unsigned i = 0; i < fmt->nb_streams; i++) {
            if (fmt->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO && --remaining == 0) {
                index = (int)i;
                break;
            }
        }
    }
    if (index < 0) { status = NO_TRACK; goto done; }
    if (selected_audio_track) {
        // Вычисляем фактический 1-индекс выбранной аудиодорожки среди аудиопотоков контейнера.
        int audio_ordinal = 0;
        for (unsigned i = 0; i <= (unsigned)index && i < fmt->nb_streams; i++) {
            if (fmt->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO) {
                audio_ordinal++;
            }
        }
        *selected_audio_track = audio_ordinal;
    }
    AVStream *stream = fmt->streams[index];
    int64_t duration = stream->duration > 0
        ? av_rescale_q(stream->duration, stream->time_base, AV_TIME_BASE_Q) : fmt->duration;
    if (duration > 0) {
        jmethodID report = (*env)->GetMethodID(env, cls, "reportDuration", "(J)V");
        if (!report) goto done;
        (*env)->CallVoidMethod(env, sink, report, (jlong)duration);
        if ((*env)->ExceptionCheck(env)) goto done;
    }
    AVCodecParameters *par = stream->codecpar;
    const AVCodec *codec = avcodec_find_decoder(par->codec_id);
    if (!codec || codec->type != AVMEDIA_TYPE_AUDIO) goto done;
    ctx = avcodec_alloc_context3(codec);
    if (!ctx || avcodec_parameters_to_context(ctx, par) < 0) goto done;
    ctx->thread_count = 1;
    ctx->pkt_timebase = fmt->streams[index]->time_base;
    if (avcodec_open2(ctx, codec, NULL) < 0) goto done;
    for (;;) {
        int ret = av_read_frame(fmt, pkt);
        int eof = ret == AVERROR_EOF;
        if (ret < 0 && !eof) goto done;
        if (!eof && pkt->stream_index != index) { av_packet_unref(pkt); continue; }
        ret = avcodec_send_packet(ctx, eof ? NULL : pkt);
        av_packet_unref(pkt);
        if (ret < 0) goto done;
        while ((ret = avcodec_receive_frame(ctx, frame)) >= 0) {
            if (convert(&o, frame) < 0) goto done;
            av_frame_unref(frame);
        }
        if (ret != AVERROR(EAGAIN) && ret != AVERROR_EOF) goto done;
        if (eof) break;
    }
    if (io->error < 0 && io->error != AVERROR_EOF) goto done;
    if (convert(&o, NULL) == 0) status = 0;
done:
    swr_free(&o.swr);
    av_channel_layout_uninit(&o.layout);
    av_frame_free(&frame);
    av_packet_free(&pkt);
    avcodec_free_context(&ctx);
    avformat_close_input(&fmt);
    if (io) av_freep(&io->buffer);
    avio_context_free(&io);
    return status;
}

JNIEXPORT jint JNICALL Java_dev_dubr1k_gigaam_audio_FfAudio_decode(
        JNIEnv *env, jobject self, jint descriptor, jint track, jobject sink) {
    (void)self;
    return decode_internal(env, descriptor, track, sink, NULL);
}

JNIEXPORT jint JNICALL Java_dev_dubr1k_gigaam_audio_FfAudio_decodeWithTrack(
        JNIEnv *env, jobject self, jint descriptor, jint track, jobject sink, jintArray selectedTrackOut) {
    (void)self;
    jint chosen = 0;
    int status = decode_internal(env, descriptor, track, sink, &chosen);
    if (!(*env)->ExceptionCheck(env) && selectedTrackOut && (*env)->GetArrayLength(env, selectedTrackOut) > 0) {
        (*env)->SetIntArrayRegion(env, selectedTrackOut, 0, 1, &chosen);
    }
    return status;
}
