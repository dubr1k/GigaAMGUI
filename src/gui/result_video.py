"""Видео и общая шкала результата. В обоих окнах один QMediaPlayer и один QVideoSink."""
from __future__ import annotations

from PyQt6.QtCore import QRectF, Qt, QTimer
from PyQt6.QtGui import QColor, QKeySequence, QPainter, QShortcut
from PyQt6.QtWidgets import (
    QButtonGroup,
    QComboBox,
    QFrame,
    QHBoxLayout,
    QLabel,
    QPushButton,
    QSizePolicy,
    QSlider,
    QSplitter,
    QStyle,
    QStyleOptionSlider,
    QVBoxLayout,
    QWidget,
)


class _Timeline(QSlider):
    """Клик перематывает к точке, перетаскивание и клавиши работают и на паузе."""

    def __init__(self, owner):
        super().__init__(Qt.Orientation.Horizontal)
        self.setObjectName("waveform_timeline")
        self.setRange(0, 0)
        self.setSingleStep(1000)
        self.setPageStep(10_000)
        owner._bilingual(self.setAccessibleName, "Позиция воспроизведения", "Playback position")
        self.actionTriggered.connect(lambda _action: owner._seek_result_to(self.sliderPosition()))

    def _jump(self, event):
        opt = QStyleOptionSlider()
        self.initStyleOption(opt)
        handle = self.style().subControlRect(
            QStyle.ComplexControl.CC_Slider, opt, QStyle.SubControl.SC_SliderHandle, self,
        )
        self.setSliderPosition(QStyle.sliderValueFromPosition(
            self.minimum(), self.maximum(), event.position().toPoint().x() - handle.width() // 2,
            max(1, self.width() - handle.width()), opt.upsideDown,
        ))
        event.accept()

    def mousePressEvent(self, event):
        if event.button() == Qt.MouseButton.LeftButton:
            self.setSliderDown(True)
            self._jump(event)
        else:
            super().mousePressEvent(event)

    def mouseMoveEvent(self, event):
        if self.isSliderDown():
            self._jump(event)
        else:
            super().mouseMoveEvent(event)

    def mouseReleaseEvent(self, event):
        if event.button() == Qt.MouseButton.LeftButton:
            self._jump(event)
            self.setSliderDown(False)
        else:
            super().mouseReleaseEvent(event)


class _ResultSplitter(QSplitter):
    """Запоминает долю видео отдельно для бокового и верхнего расположения."""

    def __init__(self, owner):
        super().__init__(Qt.Orientation.Vertical)
        self.setObjectName("result_splitter")
        self.setChildrenCollapsible(False)
        self.setHandleWidth(owner._px(9))
        self._wide = owner._px(1000)
        self._share = {Qt.Orientation.Horizontal: 0.46, Qt.Orientation.Vertical: 0.43}
        self.splitterMoved.connect(self._remember_size)

    def _remember_size(self):
        sizes = self.sizes()
        if all(sizes):
            self._share[self.orientation()] = sizes[0] / sum(sizes)

    def arrange(self):
        wide = self.width() >= self._wide and self.window().width() > self.window().height()
        orientation = Qt.Orientation.Horizontal if wide else Qt.Orientation.Vertical
        if self.orientation() != orientation:
            self.setOrientation(orientation)
        extent = (self.width() if wide else self.height()) - self.handleWidth()
        first = round(extent * self._share[orientation])
        self.setSizes([first, extent - first])

    def resizeEvent(self, event):
        super().resizeEvent(event)
        if self.count() == 2 and not self.widget(0).isHidden():
            self.arrange()


class _VideoSurface(QWidget):
    """Рисуем только видимую поверхность; смена окна не перезапускает декодер."""

    def __init__(self, owner):
        super().__init__()
        self._owner = owner
        self.setSizePolicy(QSizePolicy.Policy.Ignored, QSizePolicy.Policy.Ignored)
        self.setMinimumSize(owner._px(180), owner._px(96))
        self.setAttribute(Qt.WidgetAttribute.WA_OpaquePaintEvent)
        owner._bilingual(self.setToolTip, "Двойной клик — на весь экран", "Double-click for full screen")

    def paintEvent(self, event):
        painter = QPainter(self)
        sink = self._owner._result_video_sink
        frame = sink.videoFrame() if sink is not None else None
        if frame is not None and frame.isValid():
            frame.paint(painter, QRectF(self.rect()), self._owner._result_paint_options)
        else:
            painter.fillRect(event.rect(), Qt.GlobalColor.black)

    def mouseDoubleClickEvent(self, event):
        if event.button() == Qt.MouseButton.LeftButton:
            self._owner._toggle_result_fullscreen()
            event.accept()


class _VideoWindow(QWidget):
    def __init__(self, owner):
        super().__init__(owner, Qt.WindowType.Window)
        self._owner = owner
        self.resize(owner._px(640), owner._px(400))
        outer = QVBoxLayout(self)
        outer.setContentsMargins(0, 0, 0, 0)
        outer.setSpacing(0)
        self.surface = _VideoSurface(owner)
        outer.addWidget(self.surface, 1)
        controls = QHBoxLayout()
        margin = owner._px(6)
        controls.setContentsMargins(margin, margin, margin, margin)
        controls.setSpacing(margin)
        outer.addLayout(controls)
        self.play = owner._result_button("▶", "▶", owner._toggle_result_playback, primary=True)
        controls.addWidget(self.play)
        self.timeline = _Timeline(owner)
        owner.result_timeline.rangeChanged.connect(self.timeline.setRange)
        owner.result_timeline.valueChanged.connect(self.timeline.setValue)
        controls.addWidget(self.timeline, 1)
        self.position = QLabel()
        controls.addWidget(self.position)
        self.fullscreen = owner._result_button("На весь экран", "Full screen", owner._toggle_result_fullscreen)
        controls.addWidget(self.fullscreen)
        controls.addWidget(owner._result_button("Вернуть", "Dock", owner._dock_result_video))
        QShortcut(QKeySequence(Qt.Key.Key_Escape), self).activated.connect(self._escape)
        QShortcut(QKeySequence(Qt.Key.Key_Space), self).activated.connect(owner._toggle_result_playback)

    def _escape(self):
        if self.isFullScreen():
            self._owner._toggle_result_fullscreen()
        else:
            self._owner._dock_result_video()

    def closeEvent(self, event):
        self._owner._dock_result_video()
        event.accept()


class ResultVideoMixin:
    def _result_button(self, ru, en, callback, *, primary=False):
        button = QPushButton()
        button.setObjectName("primary_button" if primary else "secondary_button")
        button.setMinimumHeight(self._px(28))
        self._bilingual(button.setText, ru, en)
        button.clicked.connect(callback)
        return button

    def _build_result_media(self, layout):
        self._result_video_sink = None
        self._result_video_track = None
        self._result_restore_window = False
        self._result_video_timeout = QTimer(self, singleShot=True, interval=5000)
        self._result_video_timeout.timeout.connect(self._on_result_video_timeout)
        self.result_video_toolbar = QWidget()
        tools = QHBoxLayout(self.result_video_toolbar)
        tools.setContentsMargins(0, 0, 0, 0)
        tools.setSpacing(self._px(6))
        modes = QButtonGroup(self.result_video_toolbar)
        self.btn_result_video = self._result_button("Видео", "Video", lambda: self._choose_result_video(True))
        self.btn_result_audio_only = self._result_button("Только аудио", "Audio only", lambda: self._choose_result_video(False))
        for button in (self.btn_result_video, self.btn_result_audio_only):
            button.setObjectName("result_mode")
            button.setCheckable(True)
            modes.addButton(button)
            tools.addWidget(button)
        self.btn_result_popout = self._result_button("В отдельном окне", "Pop out", self._toggle_result_popout)
        self.btn_result_fullscreen = self._result_button("На весь экран", "Full screen", self._toggle_result_fullscreen)
        tools.addSpacing(self._px(5))
        tools.addWidget(self.btn_result_popout)
        tools.addWidget(self.btn_result_fullscreen)
        self.result_selection_label = QLabel()
        self.result_selection_label.setObjectName("muted_label")
        self.result_selection_label.setAlignment(Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter)
        tools.addWidget(self.result_selection_label, 1)
        self.btn_result_export_clip = self._result_button("Сохранить MP4…", "Save MP4…", self._export_result_clip)
        self._bilingual(self.btn_result_export_clip.setToolTip,
                        "Сохранить видео по выделенному тексту", "Save the video matching the selected text")
        tools.addWidget(self.btn_result_export_clip)
        self.result_video_toolbar.hide()
        layout.addWidget(self.result_video_toolbar)

        self.result_splitter = _ResultSplitter(self)
        self.result_video_surface = _VideoSurface(self)
        self.result_splitter.addWidget(self.result_video_surface)
        self.result_video_surface.hide()
        text_pane = QWidget()
        text_layout = QVBoxLayout(text_pane)
        text_layout.setContentsMargins(0, 0, 0, 0)
        text_layout.setSpacing(self._px(6))
        text_layout.addWidget(self.result_find)
        self.result_tabs.setMinimumSize(self._px(360), self._px(120))
        text_layout.addWidget(self.result_tabs, 1)
        self.result_splitter.addWidget(text_pane)
        layout.addWidget(self.result_splitter, 1)
        self._build_result_transport(layout)
        self.result_video_window = _VideoWindow(self)
        self.result_transcript_view.selectionChanged.connect(self._sync_result_selection)
        self._init_result_clip_state()

    def _build_result_transport(self, layout):
        self.result_player_panel = QFrame()
        self.result_player_panel.setObjectName("glass_panel")
        panel = QVBoxLayout(self.result_player_panel)
        panel.setContentsMargins(self._px(10), self._px(6), self._px(10), self._px(6))
        panel.setSpacing(self._px(4))
        self.result_timeline = _Timeline(self)
        panel.addWidget(self.result_timeline)
        controls = QHBoxLayout()
        controls.setSpacing(self._px(6))
        self.btn_result_back = self._result_button("−10", "−10", lambda: self._seek_result_by(-10_000))
        self.btn_result_play = self._result_button("▶", "▶", self._toggle_result_playback, primary=True)
        self.btn_result_forward = self._result_button("+10", "+10", lambda: self._seek_result_by(10_000))
        self._bilingual(self.btn_result_back.setToolTip, "На 10 секунд назад", "Back 10 seconds")
        self._bilingual(self.btn_result_forward.setToolTip, "На 10 секунд вперёд", "Forward 10 seconds")
        for button in (self.btn_result_back, self.btn_result_play, self.btn_result_forward):
            button.setMinimumWidth(self._px(48))
            controls.addWidget(button)
        self.result_speed = QComboBox()
        self.result_speed.setObjectName("compact_select")
        self.result_speed.setMinimumHeight(self._px(28))
        self._bilingual(self.result_speed.setToolTip, "Скорость воспроизведения", "Playback speed")
        for speed in (0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0):
            self.result_speed.addItem(f"{speed:g}×", speed)
        self.result_speed.setCurrentIndex(2)
        self.result_speed.currentIndexChanged.connect(self._set_result_playback_rate)
        controls.addWidget(self.result_speed)
        self.result_position_label = QLabel("00:00 / 00:00")
        self.result_position_label.setObjectName("muted_label")
        controls.addWidget(self.result_position_label)
        controls.addStretch()
        self.btn_result_play_selection = self._result_button("▶ Выделение", "▶ Play selection", self._play_result_selection)
        self._bilingual(self.btn_result_play_selection.setToolTip,
                        "Воспроизвести только выделенный фрагмент", "Play just the selected passage")
        controls.addWidget(self.btn_result_play_selection)
        controls.addSpacing(self._px(6))
        volume = QLabel()
        volume.setObjectName("muted_label")
        self._bilingual(volume.setText, "Громкость", "Volume")
        controls.addWidget(volume)
        self.result_volume = QSlider(Qt.Orientation.Horizontal)
        self.result_volume.setObjectName("volume_slider")
        self.result_volume.setRange(0, 100)
        self.result_volume.setValue(100)
        self.result_volume.setMinimumWidth(self._px(56))
        self.result_volume.setMaximumWidth(self._px(90))
        self.result_volume.valueChanged.connect(self._set_result_volume)
        volume.setBuddy(self.result_volume)
        controls.addWidget(self.result_volume)
        panel.addLayout(controls)
        self.result_player_status = QLabel()
        self.result_player_status.setTextFormat(Qt.TextFormat.PlainText)
        self.result_player_status.setObjectName("muted_label")
        self.result_player_status.setWordWrap(True)
        self.result_player_status.hide()
        panel.addWidget(self.result_player_status)
        layout.addWidget(self.result_player_panel)

    def _attach_result_video_sink(self):
        from PyQt6.QtMultimedia import QVideoFrame, QVideoSink

        self._result_video_sink = QVideoSink(self)
        self._result_paint_options = QVideoFrame.PaintOptions()
        # WA_OpaquePaintEvent: прозрачное поле по умолчанию оставляло в нём старый кадр.
        self._result_paint_options.backgroundColor = QColor(Qt.GlobalColor.black)
        self._result_video_sink.videoFrameChanged.connect(self._on_result_video_frame)
        self._result_player.setVideoSink(self._result_video_sink)

    def _on_result_video_frame(self, frame):
        if self._result_video_track is None or not self.btn_result_video.isChecked():
            return
        if frame.isValid():
            self._result_video_timeout.stop()
        if self.result_video_window.isHidden():
            self.result_video_surface.update()
        else:
            self.result_video_window.surface.update()

    def _load_result_video_tracks(self):
        player = self._result_player
        # Qt исключает прикреплённые обложки из списка воспроизводимых дорожек.
        if (self._result_video_sink is None or self._result_video_track is not None
                or self._result_fallback_attempted or self._result_player_status_key == "video_unavailable"
                or not self._result_active_audio_path
                or self._result_live_manifest or not player.hasVideo() or not player.videoTracks()):
            return
        self._result_video_track = max(0, player.activeVideoTrack())
        self.btn_result_audio_only.setEnabled(player.hasAudio())
        self.result_video_toolbar.show()
        show = not player.hasAudio() or self.user_settings.get_value("result_video_mode", "video") != "audio"
        self._choose_result_video(show, remember=False)
        if not player.hasAudio():
            self._set_result_player_status("no_audio_track")

    def _choose_result_video(self, show, *, remember=True):
        if self._result_video_track is None:
            return
        if remember:
            self.user_settings.set_value("result_video_mode", "video" if show else "audio")
        (self.btn_result_video if show else self.btn_result_audio_only).setChecked(True)
        player = self._result_player
        track = self._result_video_track if show else -1
        changed = player.activeVideoTrack() != track
        if changed:
            player.setActiveVideoTrack(track)
        if not show:
            self._result_video_timeout.stop()
            self._dock_result_video()
        else:
            self._sync_result_video_layout()
            # На паузе Qt не декодирует новый кадр сам после включения дорожки.
            if player.playbackState().name == "StoppedState" and player.mediaStatus().name != "EndOfMedia":
                player.pause()
            elif changed and player.playbackState().name == "PausedState":
                player.setPosition(player.position())
            if player.mediaStatus().name != "EndOfMedia" and not self._result_video_sink.videoFrame().isValid():
                self._result_video_timeout.start()
        self._sync_result_selection()

    def _on_result_video_timeout(self):
        if self._result_video_track is not None and not self._result_video_sink.videoFrame().isValid():
            self._result_player.setActiveVideoTrack(-1)
            self._clear_result_video()
            if self._result_player.hasAudio():
                self._set_result_player_status("video_unavailable")
            else:
                self._maybe_start_result_wav_fallback("")

    def _clear_result_video(self):
        self._result_video_timeout.stop()
        self._result_video_track = None
        self.result_video_toolbar.hide()
        self._dock_result_video()

    def _sync_result_video_layout(self):
        enabled = self._result_video_track is not None and self.btn_result_video.isChecked()
        floating = not self.result_video_window.isHidden()
        self.btn_result_popout.setVisible(enabled)
        self.btn_result_fullscreen.setVisible(enabled)
        self.result_video_surface.setVisible(enabled and not floating)
        if enabled and not floating:
            self.result_splitter.arrange()
        self._retranslate_result_video()

    def _retranslate_result_video(self):
        popup = self.result_video_window
        self.btn_result_popout.setText(self._t("Вернуть видео", "Dock video") if not popup.isHidden()
                                       else self._t("В отдельном окне", "Pop out"))
        title = self._t("Выйти (Esc)", "Exit full screen") if popup.isFullScreen() else self._t("На весь экран", "Full screen")
        self.btn_result_fullscreen.setText(title)
        popup.fullscreen.setText(title)
        popup.setWindowTitle(self.result_title.text() if self._result_video_track is not None else self._t("Видео", "Video"))

    def _toggle_result_popout(self):
        if self.result_video_window.isHidden():
            self.result_video_window.showNormal()
            self._sync_result_video_layout()
        else:
            self._dock_result_video()

    def _toggle_result_fullscreen(self):
        popup = self.result_video_window
        if popup.isFullScreen():
            if not self._result_restore_window:
                self._dock_result_video()
                return
            popup.showNormal()
        else:
            self._result_restore_window = not popup.isHidden()
            popup.showFullScreen()
        self._sync_result_video_layout()

    def _dock_result_video(self):
        popup = self.result_video_window
        popup.hide()
        popup.setWindowState(Qt.WindowState.WindowNoState)
        self._sync_result_video_layout()
