"""Плеер результата: настоящий контейнер, декодер Qt и вырезка MP4 без ASR."""

import os
import shutil
import subprocess
import sys
import time
import types

import pytest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")

from PyQt6.QtCore import QEvent, QPoint, Qt  # noqa: E402
from PyQt6.QtTest import QTest  # noqa: E402
from PyQt6.QtWidgets import QApplication, QFileDialog, QPushButton  # noqa: E402

sys.modules.setdefault("gigaam", types.SimpleNamespace(load_model=lambda *a, **k: object()))
sys.modules.setdefault("yt_dlp", types.SimpleNamespace(YoutubeDL=object))

from src.gui.app_qt import GigaTranscriberQtApp  # noqa: E402
from src.utils.audio_converter import _find_ffmpeg  # noqa: E402


def _wait_for(predicate):
    until = time.monotonic() + 4
    while not predicate() and time.monotonic() < until:
        QTest.qWait(10)
    assert predicate()


@pytest.fixture(scope="module")
def media(tmp_path_factory):
    ffmpeg = shutil.which(_find_ffmpeg())
    if not ffmpeg:
        pytest.skip("FFmpeg is required for real-media playback")
    folder = tmp_path_factory.mktemp("qt-video")
    video, audio = folder / "Запись 01.mp4", folder / "Обложка.mp4"

    def generate(*args):
        subprocess.run([ffmpeg, "-v", "error", "-nostdin", *args], check=True, timeout=10)

    generate("-f", "lavfi", "-i", "testsrc2=size=320x180:rate=25:duration=3.2",
             "-f", "lavfi", "-i", "sine=frequency=440:duration=3.2",
             "-c:v", "libx264", "-preset", "ultrafast", "-c:a", "aac", video)
    cover = folder / "cover.png"
    generate("-i", video, "-frames:v", "1", cover)
    generate("-i", video, "-i", cover, "-map", "0:a", "-map", "1:v", "-c", "copy", "-disposition:v:0", "attached_pic", audio)
    return video, audio


def _record(path):
    return {
        "file_path": str(path), "media_duration": 3.2, "saved_files": [],
        "utterances": [
            {"transcription": "Первый второй третий.", "boundaries": (0, 2), "words": [
                {"text": "Первый", "start": 0, "end": 0.6},
                {"text": "второй", "start": 0.6, "end": 1.4},
                {"text": "третий", "start": 1.5, "end": 2.0},
            ]},
            {"transcription": "Фрагмент без словарных меток.", "boundaries": (2.1, 3.2)},
        ],
    }


@pytest.fixture(scope="module")
def qt_app():
    # Keep one dispatcher alive across decoder teardown and the next window.
    return QApplication.instance() or QApplication([])


@pytest.fixture
def window(monkeypatch, tmp_path, media, qt_app):
    pytest.importorskip("PyQt6.QtMultimedia")
    monkeypatch.setenv("GIGAAM_CONFIG_DIR", str(tmp_path / "settings"))
    w = GigaTranscriberQtApp()
    assert w._ensure_result_player()
    w._result_audio_output.setMuted(True)
    w._last_processing_results = [_record(path) for path in media]
    w.resize(w._px(1280), w._px(760))
    w._show_processing_result()
    w.show()
    try:
        _wait_for(lambda: w.result_video_surface.isVisible() and w._result_video_sink.videoFrame().isValid())
        yield w
    finally:
        if w._result_clip_cancel is not None:
            w._result_clip_cancel.set()
            _wait_for(lambda: w._result_clip_cancel is None)
        w._discard_result_edit_state()
        w.close()
        w.deleteLater()
        qt_app.sendPostedEvents(None, QEvent.Type.DeferredDelete.value)
        qt_app.processEvents()


def _select(view, start, end):
    cursor = view.textCursor()
    cursor.setPosition(start)
    cursor.setPosition(end, cursor.MoveMode.KeepAnchor)
    view.setTextCursor(cursor)


def test_decoded_picture_audio_scrub_and_mode_changes(window):
    from PyQt6.QtMultimedia import QAudioBufferOutput, QMediaPlayer

    w = window
    view, player = w.result_transcript_view, w._result_player
    audio = QAudioBufferOutput(player)
    buffers = []
    audio.audioBufferReceived.connect(lambda buf: buffers.append(buf.frameCount()))
    player.setAudioBufferOutput(audio)
    assert player.hasAudio() and player.hasVideo()
    assert w.btn_result_video.isChecked() and w.result_splitter.orientation() == Qt.Orientation.Horizontal
    handle = w.result_splitter.handle(1)
    old_width = w.result_video_surface.width()
    pos = handle.rect().center()
    QTest.mousePress(handle, Qt.MouseButton.LeftButton, pos=pos)
    QTest.mouseMove(handle, pos + QPoint(40, 0))
    QTest.mouseRelease(handle, Qt.MouseButton.LeftButton, pos=pos + QPoint(40, 0))
    assert w.result_video_surface.width() > old_width
    QTest.mouseClick(view.viewport(), Qt.MouseButton.LeftButton, pos=view.word_rect(0, 1).center())
    _wait_for(lambda: player.isPlaying() and player.position() > 610 and any(buffers))
    assert view.active_key == (0, 1)
    w.result_speed.setCurrentIndex(w.result_speed.findData(1.25))
    w.result_volume.setValue(42)
    w.btn_result_audio_only.click()
    assert w.result_video_surface.isHidden() and w.btn_result_fullscreen.isHidden()
    assert player.isPlaying() and player.activeVideoTrack() == -1
    pos = player.position()
    buffers.clear()
    _wait_for(lambda: player.position() > pos and any(buffers))
    w.btn_result_video.click()
    assert player.isPlaying() and player.position() >= pos
    w.btn_result_play.click()
    assert player.playbackState() == QMediaPlayer.PlaybackState.PausedState
    w.btn_result_audio_only.click()
    slider = w.result_timeline
    QTest.mousePress(slider, Qt.MouseButton.LeftButton, pos=slider.rect().center())
    assert view.active_key == (0, 2)
    target = QPoint(slider.width() * 3 // 4, slider.height() // 2)
    QTest.mouseMove(slider, target)
    assert view.active_key == (1, None)
    QTest.mouseRelease(slider, Qt.MouseButton.LeftButton, pos=target)
    paused_at = player.position()
    assert 2300 < paused_at < 2500
    w.btn_result_video.click()
    _wait_for(lambda: abs(w._result_video_sink.videoFrame().startTime() / 1000 - paused_at) < 50)
    assert not player.isPlaying() and player.position() == paused_at
    assert player.playbackRate() == 1.25 and player.audioOutput().volume() == pytest.approx(0.42)
    QTest.keyClick(slider, Qt.Key.Key_Left)
    assert player.position() == paused_at - 1000
    QTest.mouseClick(view.viewport(), Qt.MouseButton.LeftButton, pos=view.word_rect(1).center())
    _wait_for(lambda: player.isPlaying() and player.position() >= 2100)
    assert view.active_key == (1, None)


def test_scrubbing_after_end_shows_new_frame_without_starting_playback(window):
    w = window
    player, view = w._result_player, w.result_transcript_view
    w._seek_result_to(player.duration() - 180)
    w.btn_result_play.click()
    _wait_for(lambda: player.mediaStatus().name == "EndOfMedia")
    w.btn_result_audio_only.click()
    w.btn_result_video.click()
    assert player.position() == player.duration() and not player.isPlaying()
    view.pause_follow_for_search()
    QTest.mouseClick(w.result_timeline, Qt.MouseButton.LeftButton, pos=w.result_timeline.rect().center())
    _wait_for(lambda: abs(w._result_video_sink.videoFrame().startTime() / 1000 - 1600) <= 50)
    assert not player.isPlaying() and view.is_following_playback and view.active_key == (0, 2)


def test_video_window_navigation_and_audio_cover_art(window):
    w = window
    player = w._result_player
    w.btn_result_popout.click()
    popup = w.result_video_window
    _wait_for(popup.isVisible)
    assert not w.result_video_surface.isVisible()
    popup.fullscreen.click()
    _wait_for(lambda: popup.isFullScreen() and popup.isActiveWindow())
    QTest.keyClick(popup, Qt.Key.Key_Escape)
    _wait_for(lambda: popup.isVisible() and not popup.isFullScreen())
    popup.close()
    _wait_for(w.result_video_surface.isVisible)
    w.btn_result_fullscreen.click()
    _wait_for(lambda: popup.isFullScreen() and popup.isActiveWindow())
    QTest.keyClick(popup, Qt.Key.Key_Escape)
    _wait_for(lambda: popup.isHidden() and w.result_video_surface.isVisible())
    w.btn_result_audio_only.click()
    w.result_file_picker.setCurrentIndex(1)
    _wait_for(lambda: player.hasAudio() and not player.hasVideo())
    assert w.result_video_toolbar.isHidden() and not w.btn_result_export_clip.isVisible()
    assert type(w.user_settings)().get_value("result_video_mode") == "audio"
    w.result_file_picker.setCurrentIndex(0)
    _wait_for(w.result_video_toolbar.isVisible)
    assert w.btn_result_audio_only.isChecked() and w.result_video_surface.isHidden()
    w.btn_result_video.click()
    w.btn_result_popout.click()
    popup.play.click()
    _wait_for(player.isPlaying)
    w._show_tab("journal")
    assert popup.isHidden() and not player.isPlaying() and player.source().isEmpty()
    w._show_tab("processing")
    _wait_for(w.result_video_surface.isVisible)
    w.btn_back_to_processing.click()
    assert player.source().isEmpty() and not popup.isVisible()
    w.btn_show_result.click()
    _wait_for(w.result_video_surface.isVisible)
    w.btn_result_popout.click()
    w._populate_processing_result(_record("missing-source.mp4"))
    assert not popup.isVisible() and w.result_video_toolbar.isHidden()
    assert player.source().isEmpty() and not w.btn_result_play.isEnabled()
    assert w.result_transcript_view.toPlainText() and w.result_player_status.isVisible()


def test_selection_uses_utf16_and_excludes_headers_and_spaces(window):
    w = window
    view = w.result_transcript_view
    record = w._active_processing_result.copy()
    record["utterances"] = [dict(record["utterances"][0], transcription="𐀀 Первый второй третий."), record["utterances"][1]]
    w._populate_processing_result(record)
    _wait_for(w.result_video_surface.isVisible)
    start, end = view.document_span_for(0, 1)
    _select(view, 0, 5)
    assert view.selected_interval() is None and not w.btn_result_play_selection.isEnabled()
    _select(view, start - 1, start)
    assert view.selected_interval() is None and not w.btn_result_export_clip.isEnabled()
    _select(view, start + 1, end + 1)
    assert view.selected_interval() == (600, 1400, 0)
    _select(view, start, view.document_span_for(1)[0] + 1)
    assert view.selected_interval() == (600, 3200, 0)


@pytest.mark.parametrize("prefix", ["", "𐀀 "])
def test_partial_word_times_keep_selected_untimed_speech(window, prefix):
    w = window
    view = w.result_transcript_view
    record = w._active_processing_result.copy()
    first, second = record["utterances"]
    record["utterances"] = [
        dict(first, transcription=prefix + "Первый второй третий.", words=first["words"][::2]),
        second,
    ]
    w._populate_processing_result(record)
    _wait_for(w.result_video_surface.isVisible)
    start, end = view.document_span_for(0, 0)
    third, after = view.document_span_for(0, 1)
    _select(view, end, third)
    assert view.selected_interval() == (0, 2000, 0)
    assert w.btn_result_play_selection.isEnabled() and w.btn_result_export_clip.isEnabled()
    _select(view, start, third - 1)
    assert view.selected_interval() == (0, 2000, 0)
    _select(view, third, after + 1)
    assert view.selected_interval() == (1500, 2000, 0)
    _select(view, after, after + 1)
    assert view.selected_interval() is None
    tail = view.document_span_for(1)[1]
    _select(view, tail - 1, tail)
    assert view.selected_interval() is None


def test_play_and_export_real_selection_without_changing_original(window, tmp_path, monkeypatch, media):
    w = window
    view, player = w.result_transcript_view, w._result_player
    source = media[0]
    original = source.read_bytes()
    start, end = view.document_span_for(0, 1)
    _select(view, end - 1, start + 1)
    assert view.selected_interval() == (600, 1400, 0)
    assert w.btn_result_play_selection.isEnabled() and w.btn_result_export_clip.isEnabled()
    w.btn_result_play_selection.click()
    _wait_for(lambda: player.isPlaying() and player.position() > 600)
    w.btn_result_audio_only.click()
    _wait_for(lambda: not player.isPlaying() and player.position() == 1400)
    w.btn_result_video.click()
    assert view.selected_interval() == (600, 1400, 0)
    monkeypatch.setattr(QFileDialog, "getSaveFileName", lambda *a: (str(source), ""))
    w.btn_result_export_clip.click()
    assert w._result_clip_cancel is None and source.read_bytes() == original
    dest = tmp_path / "Выделение.mp4"
    monkeypatch.setattr(QFileDialog, "getSaveFileName", lambda *a: (str(dest), ""))
    w.btn_result_export_clip.click()
    assert w.btn_result_export_clip.isEnabled() and w._result_clip_cancel is not None
    _wait_for(lambda: w._result_clip_cancel is None)
    assert dest.is_file() and source.read_bytes() == original
    assert not player.isPlaying() and player.position() == 1400
    assert view.selected_interval() == (600, 1400, 0)
    w._populate_processing_result(_record(dest))
    _wait_for(lambda: player.hasVideo() and player.hasAudio() and 760 <= player.duration() <= 850)


def test_narrow_edit_selection_and_wide_video_preserve_draft_and_scroll(window):
    w = window
    view = w.result_transcript_view
    record = w._active_processing_result.copy()
    record["utterances"] = record["utterances"] + [
        {"transcription": "Текст для проверки переноса строки. " * 4, "boundaries": (i, i + 1)}
        for i in range(4, 36)
    ]
    w._populate_processing_result(record)
    _wait_for(w.result_video_surface.isVisible)
    w.btn_result_edit.click()
    start, end = view.document_span_for(0, 1)
    _select(view, start, start)
    QTest.keyClicks(view, "X")
    _select(view, start + 1, end + 1)
    assert view.selected_interval() == (0, 2000, 0)
    cursor = view.textCursor()
    w.btn_result_details.click()
    w.result_find.button.click()
    w._set_transcript_scale(200)
    w.resize(w.minimumSize())
    _wait_for(lambda: w.result_splitter.orientation() == Qt.Orientation.Vertical)
    for language in ("en", "ru"):
        w._lang = language
        w._apply_language()
        QApplication.processEvents()
        if not w.result_find.isVisible():
            w.result_find.button.click()
            QApplication.processEvents()
        page = w._tab_pages["processing"]
        assert page.verticalScrollBar().maximum() == page.horizontalScrollBar().maximum() == 0
        for button in w._processing_result_page.findChildren(QPushButton):
            if button.isVisible() and button.objectName() != "text_button":
                assert button.width() >= button.sizeHint().width(), button.text()
                assert page.viewport().rect().contains(button.mapTo(page.viewport(), button.rect().bottomRight()))
        assert w.result_video_surface.geometry().bottom() < w.result_tabs.parentWidget().geometry().top()
        image = w.result_video_surface.grab().toImage()
        assert image.pixelColor(5, image.height() // 2).value() == 0
        assert image.pixelColor(image.width() // 2, image.height() // 2).value() > 0
        assert w.btn_result_audio_only.text() == ("Audio only" if language == "en" else "Только аудио")
    w.resize(w._px(1280), w._px(720))
    _wait_for(lambda: w.result_splitter.orientation() == Qt.Orientation.Horizontal)
    assert w.result_video_surface.geometry().right() < w.result_tabs.parentWidget().geometry().left()
    bar = view.verticalScrollBar()
    bar.setValue(bar.maximum() // 2)
    block = view.cursorForPosition(QPoint()).blockNumber()
    before = view.viewport().width()
    w.btn_result_audio_only.click()
    _wait_for(lambda: view.viewport().width() > before)
    assert view.cursorForPosition(QPoint()).blockNumber() == block
    w.btn_result_video.click()
    _wait_for(lambda: view.viewport().width() == before)
    assert view.cursorForPosition(QPoint()).blockNumber() == block
    assert view.textCursor().position() == cursor.position() and view.textCursor().anchor() == cursor.anchor()
    assert view.draft_texts() == {0: "Первый Xвторой третий."} and w._result_draft_dirty
    assert view.is_edit_mode
