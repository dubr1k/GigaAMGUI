#!/usr/bin/env python3
"""Exercise the installed media player on a disposable Windows/Linux runner.

The controller reads the DOM. Only WebDriver input and native dialogs drive
application state. The independent encoder/decoder is never put on the app PATH.
"""

import argparse
import hashlib
import json
import math
import os
import runpy
import shutil
import subprocess
import sys
import tempfile
import threading
from array import array
from contextlib import contextmanager
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
TINY = runpy.run_path(str(HERE / 'tinyasr-ui-proof.py'))
UI = TINY['UI']
WINDOWS = sys.platform == 'win32'


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def windows_meter():
    from comtypes import CLSCTX_ALL  # type: ignore[import-not-found]
    from pycaw.pycaw import AudioUtilities, EDataFlow, ERole, IAudioMeterInformation  # type: ignore[import-not-found]

    device = AudioUtilities.GetDeviceEnumerator().GetDefaultAudioEndpoint(
        EDataFlow.eRender.value, ERole.eMultimedia.value)
    name = AudioUtilities.CreateDevice(device).FriendlyName
    require('VB-Audio' in name, f'Not the expected virtual speaker: {name}')
    print('Windows render meter:', name)
    interface = device.Activate(IAudioMeterInformation._iid_, CLSCTX_ALL, None)
    return interface.QueryInterface(IAudioMeterInformation)


@contextmanager
def check_output(player, label):
    """Measure only the dedicated CI sink, never a microphone or the default source."""
    if WINDOWS:
        before = player.audible
        yield
        if player.meter is not None:
            readings = player.audible - before
            print(f'{label}: {readings} non-silent meter readings on the Windows output')
            require(readings >= 3, f'No sustained signal on the Windows output during {label}')
        return
    with tempfile.TemporaryFile() as raw:
        recorder = subprocess.Popen(['parec', '--device=proof.monitor', '--raw', '--rate=8000',
                                     '--format=s16le', '--channels=1', '--latency-msec=40'], stdout=raw)
        try:
            yield
        finally:
            recorder.terminate()
            recorder.wait(timeout=5)
            raw.seek(0)
            audible = sum(abs(sample) > 40 for sample in array('h', raw.read()))
            print(f'{label}: {audible} non-silent samples on proof.monitor')
        require(audible > 400, f'No sustained signal on the proof sink during {label}: {audible} samples')


class Media:
    def __init__(self, tools):
        self.ffmpeg = tools / 'ffmpeg.exe' if tools else 'ffmpeg'
        self.ffprobe = tools / 'ffprobe.exe' if tools else 'ffprobe'

    def run(self, *args):
        return subprocess.check_output([self.ffmpeg, '-nostdin', '-v', 'error', '-xerror', *args], timeout=30)

    def fixtures(self, folder):
        wav = TINY['materialize_fixtures'](HERE / 'tinyasr-smoke.json', folder)['ru']
        video = folder / 'meeting.mp4'
        other = folder / 'slides.mkv'
        self.run('-f', 'lavfi', '-i', 'testsrc2=size=480x270:rate=25', '-i', wav,
                 '-af', 'adelay=1500:all=1,apad=pad_dur=2', '-shortest', '-t', '15',
                 '-c:v', 'libx264', '-g', '25', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
                 '-movflags', '+faststart', video)
        self.run('-i', video, '-c', 'copy', other)
        return video, wav, other

    def fullscreen_frame(self, screenshot):
        # A working UI, seek bar and decoder clock can all surround a black
        # video plane. The actual testsrc2 picture is predominantly saturated.
        rgb = self.run('-i', screenshot, '-vf', 'scale=80:50', '-pix_fmt', 'rgb24', '-f', 'rawvideo', '-')
        pixels = zip(*[iter(rgb)] * 3, strict=True)
        colored = sum(max(p) - min(p) > 90 for p in pixels)
        print(f'{screenshot.name}: {colored} colored samples out of 4000')
        require(colored > 1600, 'No visible test picture in fullscreen')
        return rgb

    def check_clip(self, source, clip, start, end):
        streams = json.loads(subprocess.check_output([
            self.ffprobe, '-v', 'error', '-of', 'json', '-show_entries',
            'stream=codec_type,codec_name,duration,width,height', clip,
        ], timeout=15))['streams']
        print('Export', clip.name, start, end, streams)
        require(sorted(s['codec_type'] for s in streams) == ['audio', 'video'], 'Missing A/V stream')
        for stream in streams:
            require(abs(float(stream['duration']) - (end - start) / 1000) < .16, 'Wrong clip duration')
        # Decode the reference linearly, so a seek to the preceding keyframe
        # in the exporter cannot make both sides wrong in the same way.
        def frames(path, *args):
            return self.run('-i', path, *args, '-an', '-vf', 'scale=80:45:flags=area',
                            '-pix_fmt', 'gray', '-f', 'rawvideo', '-')
        decoded = frames(clip)
        count = len(decoded) // (80 * 45)
        require(count and abs(count * 40 - (end - start)) <= 40, 'Unexpected number of frames at 25 fps')
        expected = frames(source, '-ss', f'{start}ms', '-frames:v', str(count))
        mse = sum((x - y) ** 2 for x, y in zip(expected, decoded, strict=True)) / len(decoded)
        print(f'Compared {count} video frames from {start} ms, luma MSE {mse:.2f}')
        require(mse < 12, 'Exported frames do not match the selected source interval')

        # Compare actual speech, not just stream metadata. A clip of the right
        # length from the beginning of the file must fail this check.
        def samples(*args):
            return array('h', self.run(*args, '-vn', '-ac', '1', '-ar', '8000', '-f', 's16le', '-'))
        reference = samples('-ss', f'{start}ms', '-i', source, '-t', f'{end - start}ms')
        actual = samples('-i', clip)
        energy = math.sqrt(sum(x * x for x in reference) * sum(y * y for y in actual))
        require(energy and sum(x * y for x, y in zip(reference, actual, strict=False)) / energy > .65,
                'Exported speech does not match the selected source interval')


class Player(UI.WebDriver):
    meter = None
    audible = 0

    def observe(self, expr, *args):
        return self.command('POST', '/execute/sync', {'args': list(args), 'script': '''
            const q = s => document.querySelector(s), video = q('#result-video-screen video');
            const bar = q('#playback-bar'), seek = q('#playback-seek'), text = q('#result-content');
            const rect = el => el.getBoundingClientRect();
            return ''' + expr})

    def until(self, expr, seconds=12):
        def check():
            if self.meter is not None and self.meter.GetPeakValue() > .001:
                self.audible += 1
            return self.observe(expr)

        return UI.wait_for(expr, check, seconds, interval=.06)

    def shot(self, name):
        path = self.out / f'{name}.png'
        self.screenshot(path)
        require(path.is_file() and path.stat().st_size > 1000, f'No screenshot: {name}')

    def key(self, key):
        self.command('POST', '/actions', {'actions': [{'type': 'key', 'id': 'keyboard', 'actions': [
            {'type': 'keyDown', 'value': key}, {'type': 'keyUp', 'value': key},
        ]}]})

    def drag(self, start, end):
        def move(point, duration):
            return {'type': 'pointerMove', 'origin': 'viewport', 'duration': duration,
                    'x': round(point[0]), 'y': round(point[1])}
        self.command('POST', '/actions', {'actions': [{'type': 'pointer', 'id': 'mouse',
            'parameters': {'pointerType': 'mouse'}, 'actions': [
                move(start, 60), {'type': 'pointerDown', 'button': 0}, move(end, 350),
                {'type': 'pointerUp', 'button': 0},
            ]}]})

    def resize(self, width, height):
        if WINDOWS:
            import win32gui  # type: ignore[import-not-found]
            window = win32gui.GetForegroundWindow()
            require('GigaAM' in win32gui.GetWindowText(window), 'Candidate window is not active')
            win32gui.SetWindowPos(window, 0, 0, 0, width, height, 0)
        else:
            window = UI.xdotool('search', '--onlyvisible', '--name', '^GigaAM GUI$').stdout.strip()
            UI.xdotool('windowsize', window, str(width), str(height))
        self.until(f'Math.abs(innerWidth - {width}) < 55 && Math.abs(innerHeight - {height}) < 65')

    def layout(self, name):
        result = self.observe('''(() => {
            const panel = q('.result-main-card');
            const visible = [...panel.querySelectorAll('button, input, select, #result-video-screen, #result-content')]
                .filter(el => el.offsetWidth && el.offsetHeight && !text.contains(el.parentElement));
            const errors = [];
            for (const [i, el] of visible.entries()) {
                const a = rect(el);
                if (a.x < -1 || a.right > innerWidth + 1) errors.push(el.id + ' outside window');
                for (const other of visible.slice(i + 1)) {
                    const b = rect(other);
                    if (Math.min(a.right, b.right) > Math.max(a.left, b.left) + 1 &&
                        Math.min(a.bottom, b.bottom) > Math.max(a.top, b.top) + 1) errors.push(el.id + '/' + other.id);
                }
            }
            if ([text, panel, q('.main-scroll')].some(el => el.scrollWidth > el.clientWidth + 1)) errors.push('horizontal overflow');
            const scroll = q('.main-scroll');
            if (rect(bar).bottom > rect(scroll).bottom + 1 || rect(text).height < 110) errors.push('clipped transport or text');
            if (rect(q('#result-meta-footer')).bottom > rect(scroll).bottom + 1) errors.push('clipped footer');
            for (const control of text.querySelectorAll('#result-play-caret, #result-editor')) {
                const b = rect(control);
                if (b.top < rect(text).top - 1 || b.bottom > rect(text).bottom + 1) errors.push('clipped ' + control.id);
            }
            const box = rect(q('#result-video-screen'));
            return {errors, viewport:[innerWidth, innerHeight], video:[box.width, box.height], text:[rect(text).width, rect(text).height]};
        })()''')
        print('Layout', name, result)
        self.shot(name)
        require(not result['errors'], f'Layout: {result}')

    def transcribe(self, sources, output):
        TINY['await_model'](self, '#asr-model')
        TINY['select'](self, '#asr-model', TINY['MODEL'])
        TINY['select'](self, '#asr-language', 'ru')
        for index, source in enumerate(sources):
            UI.choose(self, '#choose-media', source)
            self.until(f'document.querySelectorAll("#selected-files .selected-file").length === {index + 1}')
        UI.choose(self, '#choose-output', output, folder=True)
        UI.wait_for('output directory', lambda: UI.same_path(self.property('#output-directory', 'value'), output), 15)
        self.click('#start-processing')

        def complete():
            state = self.observe('''[q('[data-page=result]').classList.contains('active'),
                q('#start-processing').disabled, q('#progress-status').textContent]''')
            require(state[0] or state[1], f'Recognition stopped: {state[2]}')
            return state[0]

        UI.wait_for('installed TinyASR transcription', complete, 420, interval=1)
        self.until('text.querySelectorAll(".transcript-word").length >= 5')
        for source in sources:
            saved = (output / f'{source.stem}.gigaam.txt').read_text(encoding='utf-8').strip()
            require('звонок' in saved.casefold(), f'Missing Russian speech in {source.name}: {saved}')
        require(self.property('#result-content pre', 'textContent').strip() ==
                (output / f'{sources[0].stem}.gigaam.txt').read_text(encoding='utf-8').strip(), 'Visible TXT mismatch')
        print('Real ASR:', self.text('#result-content pre'))

    def select_words(self):
        words = self.observe('''[...text.querySelectorAll('.transcript-word')].map(w => {
            const a = w.getClientRects()[0], b = [...w.getClientRects()].at(-1);
            return {start:+w.dataset.startMs, end:+w.dataset.endMs, label:w.textContent,
                left:[a.left+1, a.y+a.height/2], right:[b.right-1,b.y+b.height/2]};
        })''')
        first, last = words[1], words[-3]
        require(first['start'] > 0 and last['end'] - first['start'] > 750, f'No usable interval: {words}')
        self.drag(first['left'], last['right'])
        self.until('!q("#result-play-selection").disabled')
        selected = self.observe('getSelection().toString()')
        print('Selected:', selected, first['start'], last['end'])
        require(first['label'] in selected and last['label'] in selected, 'Selection lost a boundary word')
        return first['start'], last['end']

    def controls(self):
        self.until('video?.readyState >= 1 && video.videoWidth === 480 && video.videoHeight === 270')
        self.resize(1440, 900)
        self.layout('wide')
        x, y, share = self.observe('''(() => {
            const grip = q('#result-video-grip'), b = rect(grip);
            return [b.x+b.width/2,b.y+b.height/2, +grip.getAttribute('aria-valuenow')];
        })()''')
        self.drag((x, y), (x + 55, y))
        self.until(f'+q("#result-video-grip").getAttribute("aria-valuenow") > {share}')
        TINY['select'](self, '#result-video-speed', '1.25')
        self.click('#result-video-volume')
        self.until('video.playbackRate === 1.25 && video.volume > 0 && video.volume < 1')
        start = self.observe('+text.querySelectorAll(".transcript-word")[1].dataset.startMs')
        self.click(f'#result-content .transcript-word[data-start-ms="{start}"]')
        self.until(f'!video.paused && video.readyState >= 2 && Math.abs(video.currentTime*1000-{start}) < 650 && text.querySelector(".active") !== null')
        self.until(f'!video.seeking && video.currentTime*1000 > {start} + 120')
        playing = self.observe('video.currentTime')
        decoded = self.observe('video.webkitAudioDecodedByteCount')
        self.click('#result-mode-audio')
        with check_output(self, 'audio mode'):
            self.until(f'!video.offsetWidth && !video.paused && video.currentTime > {playing} + .8')
            self.layout('audio-mode')
        if WINDOWS:
            count = self.observe('video.webkitAudioDecodedByteCount')
            require(count and count >= decoded, 'WebView2 did not decode sound')
            print('WebView2 decoded audio bytes before/after hiding video:', decoded, count)
        self.click('#result-mode-video')
        self.until('video.offsetWidth && !video.paused')
        self.click('#playback-toggle')
        self.until('video.paused && !video.seeking && video.currentTime > 0')
        state = '[video.currentTime,video.volume,video.playbackRate,video.paused]'
        paused = self.observe(state)
        print('Paused after video/audio/video', paused, 'decoder counters', self.observe('''[
            video.getVideoPlaybackQuality?.().totalVideoFrames, video.webkitAudioDecodedByteCount,video.audioTracks?.length]'''))
        self.click('#result-mode-audio')
        self.click('#result-mode-video')
        require(self.observe(state) == paused and paused[2] == 1.25, 'Paused time/gain/rate changed')
        self.click('#playback-seek')
        self.until('video.paused && !video.seeking && Math.abs(video.currentTime-video.duration/2)<.3 && Math.abs(+seek.value-video.currentTime*1000)<100')
        self.click('#playback-stop')
        self.until('video.paused && video.currentTime === 0 && +seek.value === 0')

    def save_clip(self, media, source):
        start, end = self.select_words()
        selected = self.observe('getSelection().toString()')
        self.click('#result-mode-audio')
        self.click('#result-mode-video')
        require(self.observe('getSelection().toString()') == selected, 'Mode switch discarded selection')
        with check_output(self, 'MP4 selection'):
            self.click('#result-play-selection')
            self.until(f'!video.paused && video.currentTime*1000 >= {start}-50 && video.currentTime*1000 < {end}')
            self.until(f'video.paused && Math.abs(video.currentTime*1000-{end}) < 50 && Math.abs(+seek.value-{end}) < 50')
        self.shot('selection')
        clip = self.out / 'selection.mp4'
        require(not clip.exists(), 'Choose a clean proof directory')
        if WINDOWS:
            UI.choose(self, '#result-save-mp4', clip)
        else:
            thread = threading.Thread(target=self.click, args=('#result-save-mp4',), daemon=True)
            thread.start()
            title = '^Save( File)?$'
            window = UI.wait_for('native Save dialog', lambda: UI.xdotool(
                'search', '--onlyvisible', '--name', title, check=False).stdout.strip(), 15)
            UI.xdotool('windowfocus', '--sync', window)
            UI.xdotool('key', '--clearmodifiers', 'ctrl+l', 'ctrl+a')
            UI.xdotool('type', '--delay', '8', str(clip))
            UI.xdotool('key', 'Return')
            thread.join(15)
            require(not thread.is_alive(), 'Save File click did not finish')
        UI.wait_for('exported clip', lambda: clip.is_file() and clip.stat().st_size, 30)
        self.until('q("#result-feedback").textContent.includes("selection.mp4")')
        self.shot('export')
        media.check_clip(source, clip, start, end)
        if not self.observe('getSelection().toString()'):
            self.select_words()
        self.click('#result-play-selection')
        self.until(f'!video.paused && video.currentTime*1000 > {start}+200')
        self.click('#playback-toggle')
        self.until(f'video.paused && !video.seeking && video.currentTime*1000 < {end}-200')
        paused = self.observe('video.currentTime')
        self.click('#result-mode-audio')
        self.click('#playback-toggle')
        self.until(f'!video.offsetWidth && !video.paused && video.currentTime > {paused}+.1')
        self.click('#result-mode-video')
        self.until(f'video.paused && !video.seeking && Math.abs(video.currentTime*1000-{end}) < 10')
        print('PASS: resumed the paused selection in audio mode and stopped at its original end')
        self.click('#playback-stop')
        self.until('video.paused && !video.seeking && video.currentTime === 0')
        if not self.observe('getSelection().toString()'):
            self.select_words()
        self.click(f'#result-content .transcript-word[data-start-ms="{start}"]')
        self.until(f'!video.paused && !video.seeking && video.currentTime*1000 > {start}+120 && video.currentTime*1000 < {end}')
        self.click('#playback-stop')
        self.until('video.paused && !video.seeking && video.currentTime === 0')
        print('PASS: one click inside the previous selection starts at the word')

    def compact(self):
        self.resize(1024, 720)
        self.click('#result-text-scale-btn')
        self.click('#result-text-scale-popover [data-scale-value="200"]')
        self.key('\ue00c')  # Escape
        self.click('#result-find')
        self.until('!q("#result-find-bar").hidden && document.documentElement.dataset.transcriptScale === "200"')
        self.layout('compact-200')
        self.click('#result-find-close')
        self.click('#result-text-scale-btn')
        self.click('#result-text-scale-popover [data-scale-value="100"]')
        self.key('\ue00c')
        self.click('#language-toggle')
        self.until('q("#result-mode-audio").textContent === "Audio only"')
        self.until('''q("#result").textContent.trim() === "Result" &&
                   q("#global-search").placeholder.includes("Search") &&
                   q("#result-language-legend").textContent.includes("Languages detected by TinyASR: RU")''')
        self.layout('compact-en')
        self.click('#language-toggle')
        self.click('#result-edit-toggle')
        self.click('#result-editor')
        self.key('X')
        editor = '[q("#result-editor").value,q("#result-editor").selectionStart,q("#result-editor").selectionEnd]'
        draft = self.observe(editor)
        self.click('#result-mode-audio')
        self.click('#result-mode-video')
        require('X' in draft[0] and self.observe(editor) == draft, 'Lost draft/caret')
        self.layout('compact-editor')
        if self.state('#result-video-fullscreen', 'displayed'):
            self.enter_fullscreen()
            self.leave_fullscreen()
            self.until('document.activeElement === q("#result-editor") && video.paused')
            require(self.observe(editor) == draft, 'Fullscreen changed the draft or selection')
            print('PASS: fullscreen returned to the editor and preserved the caret')
        self.resize(1440, 900)
        self.click('#result-edit-toggle')
        self.click('#result-mode-audio')
        return draft[0]

    def other_files(self, draft):
        TINY['select'](self, '#result-file-select', '1')
        self.until('!video && q("#result-video-tools").hidden && q("#result-save-mp4").hidden && text.querySelectorAll(".transcript-word").length >= 5')
        start, end = self.select_words()
        with check_output(self, 'WAV selection'):
            self.click('#result-play-selection')
            self.until(f'bar.dataset.state === "error" || (bar.dataset.state === "stopped" && Math.abs(+seek.value-{end}) < 50)')
        if self.observe('bar.dataset.state === "error"'):
            reason = self.text('#playback-status')
            require(WINDOWS and self.meter is None and 'не найдено устройство воспроизведения' in reason.lower(), reason)
            require(self.observe('q("#playback-rebind").hidden'), 'A missing sound device is not a missing file')
            print('LIMIT: native WAV audio output unavailable on this runner:', reason)
        else:
            print('PASS: native audio-only selection', start, end)
        self.shot('wav')
        TINY['select'](self, '#result-file-select', '2')
        self.until('q("#result-video-screen :is(video,audio)")?.readyState >= 1')
        require(not self.state('#result-video-screen', 'displayed'), 'Lost audio-only preference')
        if self.observe('!!video'):
            self.click('#result-mode-video')
        else:
            require(self.state('#result-video-note', 'displayed'), 'No unsupported format explanation')
        self.click('#result-content .transcript-word')
        self.until('q("#result-video-screen :is(video,audio)")?.currentTime > .5 && bar.dataset.state === "playing"')
        print('MKV playback:', self.observe('q("#result-video-screen :is(video,audio)").tagName'))
        self.shot('mkv')
        TINY['select'](self, '#result-file-select', '0')
        self.until('video?.readyState >= 1 && video.paused && text.querySelector("pre") !== null')
        require(self.property('#result-content pre', 'textContent') == draft, 'Lost draft after switching files')
        self.click('#playback-toggle')
        self.until('!video.paused')
        self.click('#processing')
        self.until('!q("#result-video-screen :is(video,audio)")')
        self.click('#result')
        self.until('video?.readyState >= 1 && video.paused')
        print('PASS: file and page changes released the old player and preserved edits')

    def switch_during_seek(self):
        if not self.observe('video.offsetWidth'):
            self.click('#result-mode-video')
        times = self.observe('[...text.querySelectorAll(".transcript-word")].map(w => +w.dataset.startMs)')

        def word(index):
            self.click(f'#result-content .transcript-word[data-start-ms="{times[index]}"]')

        # A late seeked event must not resume a cancelled action or override
        # the user's last click, even when the decoder was still loading.
        word(-2)
        self.click('#playback-toggle')
        self.until(f'video.paused && !video.seeking && Math.abs(+seek.value-{times[-2]}) < 600')
        word(1)
        self.click('#playback-stop')
        self.until('video.paused && !video.seeking && video.currentTime === 0 && +seek.value === 0')
        word(1)
        word(-2)
        word(2)
        self.until(f'!video.paused && !video.seeking && video.currentTime*1000 > {times[2]}+80 && video.currentTime*1000 < {times[2]}+700')
        print('PASS: pause, stop and three consecutive word clicks during seek')
        for rate in ('1', '0.75', '1.25'):
            before = self.observe('video.currentTime')
            TINY['select'](self, '#result-video-speed', rate)
            self.until(f'!video.paused && !video.seeking && video.playbackRate === {rate} && video.currentTime > {before}+.15')
        print('PASS: changed speed while video was playing')
        # Also switch immediately after the word click, without waiting for
        # the decoder to finish seeking or paint the first frame.
        for rate in ('1', '1.25'):
            TINY['select'](self, '#result-video-speed', rate)
            self.click('#playback-stop')
            self.until('video.currentTime === 0 && !video.seeking')
            start = times[1]
            word(1)
            self.click('#result-mode-audio')
            with check_output(self, f'quick switch at {rate}x'):
                self.until(f'!video.offsetWidth && !video.paused && video.currentTime*1000 > {start} + 800')
            self.click('#result-mode-video')
            self.until('video.offsetWidth && !video.paused')
            self.click('#playback-stop')
            print('PASS: immediate video/audio/video switch on word seek at', rate)

    def enter_fullscreen(self):
        self.click('#result-video-fullscreen')
        self.until('document.fullscreenElement?.contains(video) && video.controls && !video.seeking && video.readyState >= 2')
        require(self.observe('video.paused'), 'Fullscreen unexpectedly started playback')
        if not WINDOWS:
            # A short transcript must not acquire scrollbars above the video
            # when the fullscreen panel leaves its grid track in WebKitGTK.
            require(self.observe('text.scrollWidth <= text.clientWidth && text.scrollHeight <= text.clientHeight'),
                    'Transcript overflow behind fullscreen video')

    def leave_fullscreen(self):
        if WINDOWS:
            from pywinauto import keyboard  # type: ignore[import-not-found]
            keyboard.send_keys('{ESC}')
        else:
            UI.xdotool('key', '--clearmodifiers', 'Escape')
        self.until('!document.fullscreenElement && !video.controls && text.offsetHeight > 0')

    def display_modes(self, media):
        if self.state('#result-video-pip', 'displayed'):
            self.click('#result-video-pip')
            self.until('document.pictureInPictureElement === video || q("#result-feedback").classList.contains("visible")')
            if self.observe('document.pictureInPictureElement === video'):
                self.click('#result-video-pip')
                self.until('!document.pictureInPictureElement')
                print('PASS: Picture in Picture entered and returned')
            else:
                print('LIMIT: Picture in Picture refused by WebView:', self.text('#result-feedback'))
        else:
            print('Picture in Picture is not advertised by this engine')
        if self.state('#result-video-fullscreen', 'displayed'):
            self.enter_fullscreen()
            self.shot('fullscreen')
            self.click('#result-video-screen video')
            self.until('!video.paused && video.currentTime > 1.6')
            self.shot('fullscreen-playing')
            self.leave_fullscreen()
            self.until('!video.paused')
            self.click('#playback-toggle')
            self.until('video.paused && video.currentTime > 1.6')
            first = media.fullscreen_frame(self.out / 'fullscreen.png')
            second = media.fullscreen_frame(self.out / 'fullscreen-playing.png')
            changed = sum(abs(a - b) > 60 for a, b in zip(first, second, strict=True))
            require(changed > 300, 'Fullscreen video frame frozen during playback')
            print('PASS: Fullscreen entered paused, showed moving picture and returned playing')

    def updates(self):
        self.click('#settings')
        self.click('[data-settings-section="updates"]')
        self.until('q("#update-version").textContent && !q("#update-check").disabled', 75)
        self.click('#update-check')
        self.until('!q("#update-check").disabled && q("#update-status").textContent', 75)
        status = self.text('#update-status')
        print('GitHub Releases:', self.text('#update-version'), status)
        self.shot('settings-update')
        require('Новых версий нет' in status or self.state('#update-details', 'displayed'), status)


def preview(driver, folder):
    # The installed candidate can only show a *newer*, signed release. Test its
    # reader separately on an isolated local page, never forge an update offer.
    frontend = ROOT / 'desktop/ui'
    for name in ('styles.css', 'fonts/Inter.ttf', 'release-notes/notes.js',
                 'release-notes/notes.css', 'release-notes/marked.esm.js'):
        (folder / name).parent.mkdir(exist_ok=True, parents=True)
        shutil.copyfile(frontend / name, folder / name)
    shutil.copyfile(ROOT / 'docs/RELEASE_NOTES_4.0.0.md', folder / 'notes.md')
    html = (frontend / 'index.html').read_text(encoding='utf-8')
    start = html.index('<details hidden open id="update-details">')
    panel = html[start:html.index('</details>', start) + len('</details>')]
    for theme, lang in [('light', 'ru'), ('dark', 'en')]:
        (folder / f'{theme}.html').write_text(f'''<!doctype html><html lang="{lang}" data-theme="{theme}">
            <meta charset="utf-8"><title>Release notes · component preview</title>
            <link rel="stylesheet" href="styles.css"><link rel="stylesheet" href="release-notes/notes.css">
            <article class="card maintenance-card" style="width:min(660px,100%);margin:2rem auto">{panel}</article>
            <script type="module">
              import {{setupReleaseNotes}} from './release-notes/notes.js';
              const render = setupReleaseNotes(document.querySelector('details'), document.querySelector('#update-notes'));
              render(await (await fetch('notes.md')).text());
            </script></html>''', encoding='utf-8')
    handler = partial(SimpleHTTPRequestHandler, directory=folder)
    with ThreadingHTTPServer(('127.0.0.1', 0), handler) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            for theme in ('light', 'dark'):
                url = f'http://127.0.0.1:{server.server_port}/{theme}.html'
                driver.command('POST', '/url', {'url': url})
                driver.until('document.fonts.status === "loaded" && q("#update-notes table td code") && q("#update-notes ol li") && document.querySelectorAll("#update-notes blockquote").length === 2')
                require(driver.observe('q("#update-notes").scrollWidth <= q("#update-notes").clientWidth+1'), 'Reader overflow')
                driver.shot(f'preview-{theme}-ru')
                driver.click('#update-notes p button:nth-of-type(2)')
                driver.until('document.activeElement.textContent === "English" && q("#update-notes").scrollTop > 0')
                driver.shot(f'preview-{theme}-en')
                driver.click('#update-notes-title')
                # WebKitWebDriver's displayed endpoint can return true for
                # descendants of a closed details element. Check actual layout.
                driver.until('!q("#update-details").open && q("#update-details").offsetHeight <= q("summary").offsetHeight + 1')
                driver.click('#update-notes-title')
                driver.until('q("#update-details").open && q("#update-notes").offsetHeight > 40')
        finally:
            server.shutdown()
    print('PASS: separate reader preview, real RU/EN Markdown, table, quotes, anchors, light/dark')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--app', type=Path, required=True)
    parser.add_argument('--diagnostics', type=Path, required=True)
    parser.add_argument('--tools', type=Path)
    args = parser.parse_args()
    UI.check_display()
    native = shutil.which('msedgedriver.exe' if WINDOWS else 'WebKitWebDriver')
    require(native and args.app.is_file(), 'Missing native driver or installed app')
    out = args.diagnostics.resolve()
    out.mkdir()
    with UI.proof_temporary_directory() as temp, tempfile.TemporaryDirectory(prefix='gigaam-player-', dir=Path.home()) as output:
        root = Path(temp)
        media = Media(args.tools)
        sources = media.fixtures(root / 'input')
        digest = hashlib.sha256(sources[0].read_bytes()).digest()
        os.environ['GIGAAM_DATA_DIR'] = str(root / 'models-root')
        driver = Player(args.app.resolve(), native, root / 'profile', out / 'driver.log')
        driver.out = out
        if WINDOWS and os.getenv('GIGAAM_PROOF_TEST_SPEAKERS') == '1':
            driver.meter = windows_meter()
        try:
            driver.start()
            driver.transcribe(sources, Path(output))
            driver.controls()
            driver.save_clip(media, sources[0])
            require(hashlib.sha256(sources[0].read_bytes()).digest() == digest, 'Original media changed')
            driver.other_files(driver.compact())
            driver.switch_during_seek()
            driver.display_modes(media)
            driver.updates()
            preview(driver, root / 'preview')
        except Exception:
            if driver.session:
                driver.screenshot(out / 'failure.png')
                try:
                    print('Last UI state:', driver.observe('''[innerWidth, innerHeight,q('#progress-status')?.textContent,
                        q('#result-video-note')?.innerText, q('#result-feedback')?.innerText,bar?.dataset.state,
                        q('#playback-status')?.textContent,seek?.value,video?.readyState,video?.currentTime,video?.paused,
                        video?.seeking,video?.networkState,video?.playbackRate,video?.muted,video?.offsetWidth,
                        video?.audioTracks?.[0]?.enabled,video?.played?.length,video?.error?.message]'''))
                except (OSError, UI.WebDriverError) as error:
                    print('WebView did not respond to diagnostics:', error)
            raise
        finally:
            driver.close()


if __name__ == '__main__':
    main()
