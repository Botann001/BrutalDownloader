"""Desktop client. Run `python main.py --smoke-test` for an offline UI check."""

from __future__ import annotations

import importlib
import importlib.util
import os
import re
import sys
import tempfile
import threading
from pathlib import Path
from typing import Any
from urllib.parse import parse_qsl, urlencode, urlsplit

if "--smoke-test" in sys.argv:
    os.environ["QT_QPA_PLATFORM"] = "offscreen"

from PySide6.QtCore import (
    QObject,
    QSettings,
    QStandardPaths,
    Qt,
    QThread,
    QTimer,
    QUrl,
    Signal,
    Slot,
)
from PySide6.QtGui import QCloseEvent, QColor, QDesktopServices, QFont
from PySide6.QtWidgets import (
    QApplication,
    QButtonGroup,
    QCheckBox,
    QComboBox,
    QDialog,
    QDialogButtonBox,
    QFileDialog,
    QFrame,
    QGraphicsDropShadowEffect,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QListWidget,
    QListWidgetItem,
    QMainWindow,
    QMessageBox,
    QPlainTextEdit,
    QProgressBar,
    QPushButton,
    QRadioButton,
    QScrollArea,
    QSizePolicy,
    QSlider,
    QSplitter,
    QVBoxLayout,
    QWidget,
)

try:
    from PySide6.QtMultimedia import QAudioOutput, QMediaPlayer
    from PySide6.QtMultimediaWidgets import QVideoWidget
    HAS_MULTIMEDIA = True
except ImportError:
    HAS_MULTIMEDIA = False


STYLE = """
QWidget { background: #F4F0E6; color: #111111; font-family: Consolas, monospace; font-size: 12px; }
QDialog { background: #F4F0E6; }
QLabel { background: transparent; color: #111111; }
QLabel#badge {
    background: #C6FF3D; color: #111111; border: 2px solid #111111;
    padding: 3px 8px; font-size: 10px; font-weight: bold;
}
QLabel#brandTop { color: #111111; font-size: 22px; font-weight: bold; }
QLabel#brandBox {
    background: #5B3DF5; color: #FFFFFF; border: 2px solid #111111;
    padding: 3px 10px; font-size: 18px; font-weight: bold;
}
QLabel#title { font-size: 24px; font-weight: bold; color: #111111; }
QLabel#muted { color: #4A463E; }
QLabel#section { color: #111111; font-weight: bold; }
QLabel#accentNote { color: #5B3DF5; font-weight: bold; }
QLabel#status {
    background: #C6FF3D; color: #111111; border: 2px solid #111111;
    padding: 6px 12px; font-weight: bold;
}
QFrame#sidebar { background: #FFFFFF; border-right: 3px solid #111111; }
QFrame#card { background: #FFFFFF; border: 3px solid #111111; }
QLineEdit, QComboBox, QListWidget {
    background: #F4F0E6; color: #111111; border: 2px solid #111111; padding: 9px;
    selection-background-color: #5B3DF5; selection-color: #FFFFFF;
}
QLineEdit:focus, QComboBox:focus, QListWidget:focus { border: 2px solid #5B3DF5; }
QPlainTextEdit {
    background: #111111; color: #F4F0E6; border: 3px solid #111111; padding: 10px;
    selection-background-color: #C6FF3D; selection-color: #111111;
}
QComboBox::drop-down { border-left: 2px solid #111111; width: 26px; background: #C6FF3D; }
QComboBox QAbstractItemView {
    background: #FFFFFF; color: #111111; border: 2px solid #111111;
    selection-background-color: #5B3DF5; selection-color: #FFFFFF;
}
QPushButton {
    background: #FFFFFF; color: #111111; border: 2px solid #111111;
    padding: 9px 14px; font-weight: bold;
}
QPushButton:hover { background: #E9E4D8; }
QPushButton:pressed { background: #D7D1C2; }
QPushButton#primary { color: #FFFFFF; background: #5B3DF5; border: 3px solid #111111; padding: 11px 16px; }
QPushButton#primary:hover { background: #4B2EE0; }
QPushButton#primary:disabled { color: #7C776B; background: #E5E0D5; border: 2px solid #A8A295; }
QPushButton#pop { color: #111111; background: #C6FF3D; border: 2px solid #111111; }
QPushButton#pop:hover { background: #B8F22C; }
QPushButton#cancel { color: #B42318; background: #FFFFFF; border: 2px solid #B42318; }
QPushButton#cancel:hover { background: #FEE4E2; }
QPushButton:disabled { color: #7C776B; background: #E5E0D5; border: 2px solid #A8A295; }
QRadioButton {
    background: #FFFFFF; color: #111111; border: 2px solid #111111;
    padding: 7px 14px; font-weight: bold; spacing: 0px;
}
QRadioButton::indicator { width: 0px; height: 0px; margin: 0px; border: none; }
QRadioButton:hover { background: #EAE6DC; }
QRadioButton:checked { background: #5B3DF5; color: #FFFFFF; border: 2px solid #111111; }
QRadioButton:disabled { color: #7C776B; background: #E5E0D5; border: 2px solid #A8A295; }
QCheckBox { spacing: 8px; background: transparent; color: #111111; font-weight: bold; }
QCheckBox::indicator { width: 16px; height: 16px; border: 2px solid #111111; background: #FFFFFF; }
QCheckBox::indicator:checked { background: #C6FF3D; border: 2px solid #111111; }
QProgressBar {
    background: #FFFFFF; color: #111111; border: 3px solid #111111;
    min-height: 22px; text-align: center; font-weight: bold;
}
QProgressBar::chunk { background: #C6FF3D; }
QSlider::groove:horizontal { background: #E5E0D5; height: 8px; border: 2px solid #111111; }
QSlider::handle:horizontal { background: #5B3DF5; border: 2px solid #111111; width: 16px; margin: -6px 0; }
QSplitter::handle { background: #111111; height: 2px; }
QScrollArea { border: none; background: transparent; }
QToolTip { background: #C6FF3D; color: #111111; border: 2px solid #111111; }
"""


DARK_STYLE = """
QWidget { background: #121218; color: #F4F0E6; font-family: Consolas, monospace; font-size: 12px; }
QDialog { background: #121218; }
QLabel { background: transparent; color: #F4F0E6; }
QLabel#badge {
    background: #C6FF3D; color: #111111; border: 2px solid #E8E3D9;
    padding: 3px 8px; font-size: 10px; font-weight: bold;
}
QLabel#brandTop { color: #F4F0E6; font-size: 22px; font-weight: bold; }
QLabel#brandBox {
    background: #6B4EFF; color: #FFFFFF; border: 2px solid #E8E3D9;
    padding: 3px 10px; font-size: 18px; font-weight: bold;
}
QLabel#title { font-size: 24px; font-weight: bold; color: #F4F0E6; }
QLabel#muted { color: #B0ACA3; }
QLabel#section { color: #F4F0E6; font-weight: bold; }
QLabel#accentNote { color: #C6FF3D; font-weight: bold; }
QLabel#status {
    background: #C6FF3D; color: #111111; border: 2px solid #E8E3D9;
    padding: 6px 12px; font-weight: bold;
}
QFrame#sidebar { background: #1C1C26; border-right: 3px solid #E8E3D9; }
QFrame#card { background: #1C1C26; border: 3px solid #E8E3D9; }
QLineEdit, QComboBox, QListWidget {
    background: #121218; color: #F4F0E6; border: 2px solid #E8E3D9; padding: 9px;
    selection-background-color: #6B4EFF; selection-color: #FFFFFF;
}
QLineEdit:focus, QComboBox:focus, QListWidget:focus { border: 2px solid #C6FF3D; }
QPlainTextEdit {
    background: #09090D; color: #F4F0E6; border: 3px solid #4A4A62; padding: 10px;
    selection-background-color: #C6FF3D; selection-color: #111111;
}
QComboBox::drop-down { border-left: 2px solid #E8E3D9; width: 26px; background: #C6FF3D; }
QComboBox QAbstractItemView {
    background: #1C1C26; color: #F4F0E6; border: 2px solid #E8E3D9;
    selection-background-color: #6B4EFF; selection-color: #FFFFFF;
}
QPushButton {
    background: #1C1C26; color: #F4F0E6; border: 2px solid #E8E3D9;
    padding: 9px 14px; font-weight: bold;
}
QPushButton:hover { background: #2A2A38; }
QPushButton:pressed { background: #363648; }
QPushButton#primary { color: #FFFFFF; background: #6B4EFF; border: 3px solid #E8E3D9; padding: 11px 16px; }
QPushButton#primary:hover { background: #5538E6; }
QPushButton#primary:disabled { color: #7F7B72; background: #242430; border: 2px solid #4A4A5E; }
QPushButton#pop { color: #111111; background: #C6FF3D; border: 2px solid #111111; }
QPushButton#pop:hover { background: #B8F22C; }
QPushButton#cancel { color: #FF7A70; background: #1C1C26; border: 2px solid #FF7A70; }
QPushButton#cancel:hover { background: #381C1E; }
QPushButton:disabled { color: #7F7B72; background: #242430; border: 2px solid #4A4A5E; }
QRadioButton {
    background: #1C1C26; color: #F4F0E6; border: 2px solid #E8E3D9;
    padding: 7px 14px; font-weight: bold; spacing: 0px;
}
QRadioButton::indicator { width: 0px; height: 0px; margin: 0px; border: none; }
QRadioButton:hover { background: #2A2A38; }
QRadioButton:checked { background: #6B4EFF; color: #FFFFFF; border: 2px solid #E8E3D9; }
QRadioButton:disabled { color: #7F7B72; background: #242430; border: 2px solid #4A4A5E; }
QCheckBox { spacing: 8px; background: transparent; color: #F4F0E6; font-weight: bold; }
QCheckBox::indicator { width: 16px; height: 16px; border: 2px solid #E8E3D9; background: #121218; }
QCheckBox::indicator:checked { background: #C6FF3D; border: 2px solid #E8E3D9; }
QProgressBar {
    background: #1C1C26; color: #F4F0E6; border: 3px solid #E8E3D9;
    min-height: 22px; text-align: center; font-weight: bold;
}
QProgressBar::chunk { background: #6B4EFF; }
QSlider::groove:horizontal { background: #242430; height: 8px; border: 2px solid #E8E3D9; }
QSlider::handle:horizontal { background: #C6FF3D; border: 2px solid #111111; width: 16px; margin: -6px 0; }
QSplitter::handle { background: #E8E3D9; height: 2px; }
QScrollArea { border: none; background: transparent; }
QToolTip { background: #C6FF3D; color: #111111; border: 2px solid #111111; }
"""


def add_hard_shadow(widget: QWidget, offset: int = 5) -> QGraphicsDropShadowEffect:
    shadow = QGraphicsDropShadowEffect(widget)
    shadow.setBlurRadius(0)
    shadow.setOffset(offset, offset)
    shadow.setColor(QColor("#111111"))
    widget.setGraphicsEffect(shadow)
    return shadow


def label(text: str, name: str = "", wrap: bool = False) -> QLabel:
    widget = QLabel(text)
    widget.setObjectName(name)
    widget.setWordWrap(wrap)
    widget.setTextFormat(Qt.TextFormat.PlainText)
    return widget


def clean_message(value: Any) -> str:
    """Keep backend errors useful, without rendering stack traces or rich text."""
    text = str(value).strip()
    if "traceback" in text.lower():
        return "Backend melaporkan kesalahan. Periksa URL, koneksi, dan dependensi."
    return (text.splitlines()[0][:500] if text else "Operasi tidak dapat diselesaikan.")


_MAX_DOWNLOAD_HISTORY = 200
_TRACKING_QUERY_PARAMS = frozenset({
    "si",
    "igsh",
    "igshid",
    "fbclid",
    "gclid",
    "feature",
    "pp",
    "s",
    "t",
    "ref",
    "ref_src",
    "ref_url",
    "mibextid",
})


def normalize_download_url(raw_url: str) -> str:
    """Canonicalize URLs so equivalent share/tracking links match cleanly."""
    trimmed = raw_url.strip()
    if not trimmed:
        return ""
    try:
        parsed = urlsplit(trimmed)
        scheme = parsed.scheme.lower()
        host = (parsed.hostname or "").lower()
        if host.startswith("www."):
            host = host[4:]
        if host in ("m.youtube.com", "music.youtube.com"):
            host = "youtube.com"
        elif host in ("twitter.com", "mobile.twitter.com", "m.twitter.com"):
            host = "x.com"
        elif host == "m.facebook.com":
            host = "facebook.com"

        if not scheme or not host:
            return trimmed.split("#", 1)[0].rstrip("/")

        port = parsed.port
        port_suffix = ""
        if port is not None and not ((scheme == "http" and port == 80) or (scheme == "https" and port == 443)):
            port_suffix = f":{port}"

        path = re.sub(r"/{2,}", "/", parsed.path or "")
        if len(path) > 1:
            path = path.rstrip("/")

        pairs = [
            (k, v)
            for k, v in parse_qsl(parsed.query, keep_blank_values=True)
            if not k.lower().startswith("utm_") and k.lower() not in _TRACKING_QUERY_PARAMS
        ]

        if host == "youtu.be" and len(path) > 1:
            video_id = path.lstrip("/").split("/", 1)[0]
            if video_id:
                host = "youtube.com"
                path = "/watch"
                pairs = [(k, v) for k, v in pairs if k != "v"] + [("v", video_id)]

        query = urlencode(sorted(pairs), doseq=True)
        normalized = f"{scheme}://{host}{port_suffix}{path}"
        return f"{normalized}?{query}" if query else normalized
    except ValueError:
        return trimmed.split("#", 1)[0].rstrip("/")


class Worker(QObject):
    result = Signal(object)
    failed = Signal(str, bool)
    progress = Signal(int, str)
    log = Signal(str)
    finished = Signal()

    def __init__(self, operation: str, values: dict[str, Any], items: list[Any], cancel: threading.Event):
        super().__init__()
        self.operation = operation
        self.values = values.copy()
        self.items = list(items)
        self.cancel = cancel

    @Slot()
    def run(self) -> None:
        engine = None
        try:
            # Importing extractors and all network/filesystem work stays off the UI thread.
            engine = importlib.import_module("engine")
            if self.cancel.is_set():
                raise engine.DownloadCancelled("Operasi dibatalkan.")
            if self.operation == "trim":
                result = [engine.trim_video(
                    self.values["input_path"],
                    self.values["output_dir"],
                    self.values["start_ms"],
                    self.values["end_ms"],
                    self.cancel,
                    self.progress.emit,
                    self.log.emit,
                    self.values.get("title"),
                )]
            else:
                options = engine.DownloadOptions(**self.values)
                if self.operation == "inspect":
                    result = engine.inspect_media(options, self.cancel, self.log.emit)
                else:
                    result = engine.download_media(
                        options, self.items, self.cancel, self.progress.emit, self.log.emit,
                    )
            if self.cancel.is_set():
                raise engine.DownloadCancelled("Operasi dibatalkan.")
            self.result.emit(result)
        except Exception as exc:
            if engine is not None and isinstance(exc, engine.DownloadCancelled):
                self.failed.emit("Operasi dibatalkan.", True)
            elif engine is not None and isinstance(exc, engine.DownloadError):
                self.failed.emit(clean_message(exc), False)
            elif isinstance(exc, ImportError):
                self.failed.emit("Backend atau dependensi belum tersedia. Periksa instalasi desktop dan engine.py.", False)
            else:
                self.failed.emit("Operasi gagal. Periksa URL, izin folder, koneksi, dan dependensi backend.", False)
        finally:
            self.finished.emit()


class MediaSelectionDialog(QDialog):
    def __init__(self, items: list[Any], selected: list[Any], parent: QWidget):
        super().__init__(parent)
        self.setWindowTitle("Pilih media / carousel")
        self.resize(640, 430)
        self.items = items
        layout = QVBoxLayout(self)
        layout.addWidget(label("PILIH MEDIA", "section"))
        layout.addWidget(label("Centang semua atau hanya item yang ingin diunduh.", "muted", True))
        controls = QHBoxLayout()
        all_button = QPushButton("Pilih semua")
        none_button = QPushButton("Kosongkan")
        controls.addWidget(all_button)
        controls.addWidget(none_button)
        controls.addStretch()
        layout.addLayout(controls)
        self.list = QListWidget()
        self.list.setWordWrap(True)
        for media in items:
            row = QListWidgetItem(f"{media.index:02d}  [{media.kind}] {media.title}\n     Sumber: {media.source}")
            row.setFlags(row.flags() | Qt.ItemFlag.ItemIsUserCheckable)
            row.setCheckState(Qt.CheckState.Checked if media in selected else Qt.CheckState.Unchecked)
            row.setToolTip(str(media.url))
            self.list.addItem(row)
        layout.addWidget(self.list)
        self.count = label("", "muted")
        layout.addWidget(self.count)
        buttons = QDialogButtonBox(QDialogButtonBox.StandardButton.Ok | QDialogButtonBox.StandardButton.Cancel)
        self.ok = buttons.button(QDialogButtonBox.StandardButton.Ok)
        self.ok.setText("Gunakan pilihan")
        buttons.button(QDialogButtonBox.StandardButton.Cancel).setText("Batal")
        buttons.accepted.connect(self.accept)
        buttons.rejected.connect(self.reject)
        layout.addWidget(buttons)
        all_button.clicked.connect(lambda: self.set_all(True))
        none_button.clicked.connect(lambda: self.set_all(False))
        self.list.itemChanged.connect(self.update_count)
        self.update_count()

    def selected_items(self) -> list[Any]:
        return [item for index, item in enumerate(self.items)
                if self.list.item(index).checkState() == Qt.CheckState.Checked]

    def set_all(self, checked: bool) -> None:
        for index in range(self.list.count()):
            self.list.item(index).setCheckState(Qt.CheckState.Checked if checked else Qt.CheckState.Unchecked)

    def update_count(self) -> None:
        count = len(self.selected_items())
        self.count.setText(f"{count} dari {len(self.items)} item dipilih")
        self.ok.setEnabled(count > 0)


def format_trim_timestamp(ms: int) -> str:
    safe_ms = max(0, int(ms))
    total_sec = safe_ms // 1000
    tenths = (safe_ms % 1000) // 100
    hours = total_sec // 3600
    minutes = (total_sec % 3600) // 60
    seconds = total_sec % 60
    if hours > 0:
        return f"{hours}:{minutes:02d}:{seconds:02d}.{tenths}"
    return f"{minutes:02d}:{seconds:02d}.{tenths}"


class VideoTrimDialog(QDialog):
    def __init__(self, video_path: Path, parent: QWidget | None = None):
        super().__init__(parent)
        self.setWindowTitle("Preview & Potong Video")
        self.resize(760, 650)
        self.video_path = Path(video_path)
        self.choice = "cancel"
        self.duration_ms = 0
        self.start_ms = 0
        self.end_ms = 0
        self._preview_selection_only = False
        self._player = None
        self._audio_output = None

        layout = QVBoxLayout(self)
        layout.setSpacing(10)

        top = QHBoxLayout()
        badge = label("PREVIEW & POTONG VIDEO", "badge")
        badge.setSizePolicy(QSizePolicy.Policy.Maximum, QSizePolicy.Policy.Preferred)
        top.addWidget(badge)
        top.addStretch()
        self.playhead_label = label("00:00.0 / 00:00.0", "muted")
        top.addWidget(self.playhead_label)
        layout.addLayout(top)

        if HAS_MULTIMEDIA:
            video_frame = QFrame()
            video_frame.setStyleSheet("background: #000000; border: 3px solid #111111;")
            vf_layout = QVBoxLayout(video_frame)
            vf_layout.setContentsMargins(0, 0, 0, 0)
            self.video_widget = QVideoWidget()
            self.video_widget.setMinimumSize(640, 320)
            vf_layout.addWidget(self.video_widget)
            layout.addWidget(video_frame, 1)
        else:
            layout.addWidget(label("Preview video tidak tersedia (QtMultimedia belum terpasang).", "muted", True))

        self.scrub_slider = QSlider(Qt.Orientation.Horizontal)
        self.scrub_slider.setRange(0, 0)
        layout.addWidget(self.scrub_slider)

        play_row = QHBoxLayout()
        self.play_button = QPushButton("▶ Putar / Jeda")
        self.preview_clip_button = QPushButton("▶ Putar Pilihan")
        self.preview_clip_button.setObjectName("pop")
        play_row.addWidget(self.play_button)
        play_row.addWidget(self.preview_clip_button)
        play_row.addStretch()
        layout.addLayout(play_row)

        range_card = QFrame()
        range_card.setObjectName("card")
        rc = QVBoxLayout(range_card)
        rc.setContentsMargins(12, 10, 12, 10)
        rc.setSpacing(8)

        start_row = QHBoxLayout()
        self.start_label = label("MULAI: 00:00.0", "section")
        self.start_minus = QPushButton("-1s")
        self.start_plus = QPushButton("+1s")
        self.set_start_here = QPushButton("Set Mulai dari Posisi")
        start_row.addWidget(self.start_label)
        start_row.addStretch()
        start_row.addWidget(self.start_minus)
        start_row.addWidget(self.start_plus)
        start_row.addWidget(self.set_start_here)
        rc.addLayout(start_row)

        self.start_slider = QSlider(Qt.Orientation.Horizontal)
        self.start_slider.setRange(0, 0)
        rc.addWidget(self.start_slider)

        end_row = QHBoxLayout()
        self.end_label = label("AKHIR: 00:00.0", "section")
        self.end_minus = QPushButton("-1s")
        self.end_plus = QPushButton("+1s")
        self.set_end_here = QPushButton("Set Akhir dari Posisi")
        end_row.addWidget(self.end_label)
        end_row.addStretch()
        end_row.addWidget(self.end_minus)
        end_row.addWidget(self.end_plus)
        end_row.addWidget(self.set_end_here)
        rc.addLayout(end_row)

        self.end_slider = QSlider(Qt.Orientation.Horizontal)
        self.end_slider.setRange(0, 0)
        rc.addWidget(self.end_slider)

        self.clip_duration_label = label("DURASI POTONGAN: 00:00.0", "accentNote")
        rc.addWidget(self.clip_duration_label)
        layout.addWidget(range_card)

        actions = QHBoxLayout()
        self.save_trim_btn = QPushButton("Potong && Simpan")
        self.save_trim_btn.setObjectName("primary")
        self.save_full_btn = QPushButton("Simpan Utuh")
        self.save_full_btn.setObjectName("pop")
        self.cancel_btn = QPushButton("Batal")
        actions.addWidget(self.save_trim_btn, 1)
        actions.addWidget(self.save_full_btn)
        actions.addWidget(self.cancel_btn)
        layout.addLayout(actions)

        self.save_trim_btn.clicked.connect(self._accept_trim)
        self.save_full_btn.clicked.connect(self._accept_full)
        self.cancel_btn.clicked.connect(self.reject)

        self.play_button.clicked.connect(self._toggle_play)
        self.preview_clip_button.clicked.connect(self._play_selected_clip)
        self.scrub_slider.sliderMoved.connect(self._seek_to)
        self.start_slider.valueChanged.connect(self._on_start_changed)
        self.end_slider.valueChanged.connect(self._on_end_changed)
        self.start_minus.clicked.connect(lambda: self._nudge(-1000, 0))
        self.start_plus.clicked.connect(lambda: self._nudge(1000, 0))
        self.end_minus.clicked.connect(lambda: self._nudge(0, -1000))
        self.end_plus.clicked.connect(lambda: self._nudge(0, 1000))
        self.set_start_here.clicked.connect(lambda: self._set_from_playhead(True))
        self.set_end_here.clicked.connect(lambda: self._set_from_playhead(False))

        if HAS_MULTIMEDIA:
            self._player = QMediaPlayer(self)
            self._audio_output = QAudioOutput(self)
            self._player.setAudioOutput(self._audio_output)
            self._player.setVideoOutput(self.video_widget)
            self._player.setLoops(QMediaPlayer.Loops.Infinite)
            self._player.durationChanged.connect(self._on_duration_changed)
            self._player.positionChanged.connect(self._on_position_changed)
            self._player.setSource(QUrl.fromLocalFile(str(self.video_path)))
            self._player.play()

    def _on_duration_changed(self, duration: int) -> None:
        if duration <= 0:
            return
        self.duration_ms = duration
        self.start_ms = 0
        self.end_ms = duration
        for slider in (self.scrub_slider, self.start_slider, self.end_slider):
            slider.blockSignals(True)
            slider.setRange(0, duration)
            slider.blockSignals(False)
        self.end_slider.blockSignals(True)
        self.end_slider.setValue(duration)
        self.end_slider.blockSignals(False)
        self._sync_labels()

    def _on_position_changed(self, pos: int) -> None:
        self.playhead_label.setText(f"{format_trim_timestamp(pos)} / {format_trim_timestamp(self.duration_ms)}")
        if not self.scrub_slider.isSliderDown():
            self.scrub_slider.blockSignals(True)
            self.scrub_slider.setValue(pos)
            self.scrub_slider.blockSignals(False)
        if self._preview_selection_only and self._player is not None and pos >= self.end_ms:
            self._player.setPosition(self.start_ms)

    def _sync_labels(self) -> None:
        self.start_label.setText(f"MULAI: {format_trim_timestamp(self.start_ms)}")
        self.end_label.setText(f"AKHIR: {format_trim_timestamp(self.end_ms)}")
        clip = max(0, self.end_ms - self.start_ms)
        self.clip_duration_label.setText(f"DURASI POTONGAN: {format_trim_timestamp(clip)}")
        self.playhead_label.setText(f"{format_trim_timestamp(self.scrub_slider.value())} / {format_trim_timestamp(self.duration_ms)}")

    def _apply_range(self, start: int, end: int, seek_target: int | None = None) -> None:
        if self.duration_ms <= 0:
            return
        min_span = min(500, self.duration_ms)
        start = max(0, min(start, self.duration_ms - min_span))
        end = max(min_span, min(end, self.duration_ms))
        if end - start < min_span:
            end = min(self.duration_ms, start + min_span)
            start = max(0, end - min_span)
        self.start_ms = start
        self.end_ms = end
        self.start_slider.blockSignals(True)
        self.start_slider.setValue(start)
        self.start_slider.blockSignals(False)
        self.end_slider.blockSignals(True)
        self.end_slider.setValue(end)
        self.end_slider.blockSignals(False)
        self._sync_labels()
        if seek_target is not None and self._player is not None:
            self._player.setPosition(seek_target)

    def _on_start_changed(self, value: int) -> None:
        self._preview_selection_only = False
        end = max(self.end_ms, min(self.duration_ms, value + min(500, self.duration_ms)))
        self._apply_range(value, end, value)

    def _on_end_changed(self, value: int) -> None:
        self._preview_selection_only = False
        start = min(self.start_ms, max(0, value - min(500, self.duration_ms)))
        self._apply_range(start, value, value)

    def _nudge(self, d_start: int, d_end: int) -> None:
        self._preview_selection_only = False
        target = self.start_ms + d_start if d_start else self.end_ms + d_end
        self._apply_range(self.start_ms + d_start, self.end_ms + d_end, target)

    def _set_from_playhead(self, is_start: bool) -> None:
        pos = self._player.position() if self._player is not None else self.scrub_slider.value()
        if is_start:
            self._on_start_changed(pos)
        else:
            self._on_end_changed(pos)

    def _seek_to(self, pos: int) -> None:
        if self._player is not None:
            self._player.setPosition(pos)

    def _toggle_play(self) -> None:
        self._preview_selection_only = False
        if self._player is None:
            return
        if self._player.playbackState() == QMediaPlayer.PlaybackState.PlayingState:
            self._player.pause()
        else:
            self._player.play()

    def _play_selected_clip(self) -> None:
        if self._player is None:
            return
        self._preview_selection_only = True
        self._player.setPosition(self.start_ms)
        self._player.play()

    def _release_player(self) -> None:
        if self._player is not None:
            self._player.stop()
            self._player.setSource(QUrl())
            self._player.deleteLater()
            self._player = None
        if self._audio_output is not None:
            self._audio_output.deleteLater()
            self._audio_output = None

    def _accept_trim(self) -> None:
        self.choice = "trim"
        self.accept()

    def _accept_full(self) -> None:
        self.choice = "full"
        self.accept()

    def done(self, result: int) -> None:
        self._release_player()
        super().done(result)


class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle("Brutal Downloader")
        self.resize(1120, 880)
        self.setMinimumSize(680, 640)
        self._thread: QThread | None = None
        self._worker: Worker | None = None
        self._cancel = threading.Event()
        self._closing = False
        self._operation = ""
        self._result: Any = None
        self._failure: tuple[str, bool] | None = None
        self._items: list[Any] = []
        self._selected: list[Any] = []
        self._inspected: dict[str, Any] | None = None
        self._last_destination: Path | None = None
        self._shadows: list[QGraphicsDropShadowEffect] = []
        self._settings = QSettings("BrutalDownloader", "Desktop")
        self._dark_mode = bool(self._settings.value("dark_mode", False, type=bool))
        raw_history = self._settings.value("downloaded_urls", [])
        if isinstance(raw_history, str):
            raw_history = [raw_history] if raw_history.strip() else []
        self._downloaded_urls: list[str] = [
            str(entry).strip() for entry in (raw_history or []) if str(entry).strip()
        ][-_MAX_DOWNLOAD_HISTORY:]
        self._confirmed_duplicate_url: str | None = None
        self._trim_staging_dir: tempfile.TemporaryDirectory[str] | None = None
        self._trim_final_destination: Path | None = None
        self._trim_source_url: str = ""
        self._trim_queue: list[Path] = []
        self._trim_saved_paths: list[Path] = []
        self._trim_cancelled_count = 0
        self._build_ui()
        self.apply_theme(self._dark_mode, persist=False)
        self._update_controls()
        self.append_log("Siap. Tempel URL, inspeksi media, lalu unduh pilihan Anda.")

    def _build_ui(self) -> None:
        root = QWidget()
        self.setCentralWidget(root)
        shell = QHBoxLayout(root)
        shell.setContentsMargins(0, 0, 0, 0)
        shell.setSpacing(0)
        self.sidebar = QFrame()
        self.sidebar.setObjectName("sidebar")
        self.sidebar.setFixedWidth(220)
        side = QVBoxLayout(self.sidebar)
        side.setContentsMargins(20, 26, 20, 22)
        badge = label("ALL-IN-ONE EXTRACTOR", "badge")
        badge.setSizePolicy(QSizePolicy.Policy.Maximum, QSizePolicy.Policy.Preferred)
        side.addWidget(badge)
        side.addSpacing(10)
        side.addWidget(label("Brutal", "brandTop"))
        brand_box = label("Downloader", "brandBox")
        brand_box.setSizePolicy(QSizePolicy.Policy.Maximum, QSizePolicy.Policy.Preferred)
        side.addWidget(brand_box)
        side.addSpacing(22)
        side.addWidget(label("01 / TEMPEL URL\n\n02 / INSPEKSI\n\n03 / PILIH MEDIA\n\n04 / UNDUH", "muted"))
        side.addStretch()
        side.addWidget(label("TANPA KONVERSI.\nFILE DARI SUMBER.", "accentNote", True))
        side.addSpacing(12)
        side.addWidget(label("Unduh hanya konten yang Anda miliki atau diizinkan untuk disimpan.", "muted", True))
        shell.addWidget(self.sidebar)
        content = QVBoxLayout()
        content.setContentsMargins(22, 22, 22, 18)
        content.setSpacing(14)
        shell.addLayout(content, 1)
        header = QHBoxLayout()
        heading = QVBoxLayout()
        heading.addWidget(label("AMBIL. SIMPAN. SELESAI.", "title"))
        heading.addWidget(label("TikTok / Instagram / YouTube / X / Facebook", "muted"))
        header.addLayout(heading, 1)
        header_actions = QHBoxLayout()
        header_actions.setSpacing(8)
        self.theme_button = QPushButton("Mode Gelap")
        self.theme_button.setAccessibleName("Ubah tema")
        self.theme_button.clicked.connect(self.toggle_theme)
        about = QPushButton("Tentang")
        about.clicked.connect(self.show_about)
        header_actions.addWidget(self.theme_button)
        header_actions.addWidget(about)
        header.addLayout(header_actions, 0)
        content.addLayout(header)
        splitter = QSplitter(Qt.Orientation.Vertical)
        content.addWidget(splitter, 1)
        scroll = QScrollArea()
        scroll.setWidgetResizable(True)
        scroll.setHorizontalScrollBarPolicy(Qt.ScrollBarPolicy.ScrollBarAlwaysOff)
        form = QWidget()
        layout = QVBoxLayout(form)
        layout.setContentsMargins(2, 2, 12, 8)
        layout.setSpacing(12)

        url_card = QFrame()
        url_card.setObjectName("card")
        self._shadows.append(add_hard_shadow(url_card, 5))
        url_card_layout = QVBoxLayout(url_card)
        url_card_layout.setContentsMargins(14, 12, 14, 12)
        url_card_layout.setSpacing(8)
        url_card_layout.addWidget(label("01 / TARGET URL", "section"))
        url_row = QHBoxLayout()
        self.url = QLineEdit()
        self.url.setPlaceholderText("Tempel link video / reel / post...")
        self.url.setAccessibleName("URL media")
        self.paste = QPushButton("Tempel")
        self.paste.setObjectName("pop")
        self.clear = QPushButton("Hapus")
        self.paste.clicked.connect(self.paste_url)
        self.clear.clicked.connect(self.url.clear)
        url_row.addWidget(self.url, 1)
        url_row.addWidget(self.paste)
        url_row.addWidget(self.clear)
        url_card_layout.addLayout(url_row)
        url_card_layout.addWidget(label("Inspeksi/unduh dapat mengirim URL ke resolver pihak ketiga SnapSave / curl-x / TwitterVideoDownloader.", "muted", True))
        layout.addWidget(url_card)

        options_card = QFrame()
        options_card.setObjectName("card")
        self._shadows.append(add_hard_shadow(options_card, 5))
        options_card_layout = QVBoxLayout(options_card)
        options_card_layout.setContentsMargins(14, 12, 14, 12)
        options_card_layout.setSpacing(8)
        settings = QHBoxLayout()
        platform_col = QVBoxLayout()
        platform_col.addWidget(label("02 / PLATFORM", "section"))
        self.platform = QComboBox()
        for title, value in [("Deteksi otomatis", "AUTO-DETECT"), ("YouTube", "YOUTUBE"),
                             ("Instagram", "INSTAGRAM"), ("TikTok", "TIKTOK"),
                             ("Twitter / X", "TWITTER / X"), ("Facebook", "FACEBOOK"),
                             ("Tautan langsung", "DIRECT LINK")]:
            self.platform.addItem(title, value)
        self.platform.setAccessibleName("Platform")
        platform_col.addWidget(self.platform)
        settings.addLayout(platform_col, 1)
        quality_col = QVBoxLayout()
        quality_col.addWidget(label("03 / KUALITAS", "section"))
        self.quality = QWidget()
        quality_buttons = QHBoxLayout(self.quality)
        quality_buttons.setContentsMargins(0, 0, 0, 0)
        quality_buttons.setSpacing(8)
        self.quality_group = QButtonGroup(self)
        for text in ("BEST", "720", "480", "360"):
            button = QRadioButton(text)
            button.setAccessibleName(f"Kualitas {text}")
            self.quality_group.addButton(button)
            quality_buttons.addWidget(button)
            if text == "BEST":
                button.setChecked(True)
        quality_col.addWidget(self.quality)
        settings.addLayout(quality_col, 1)
        options_card_layout.addLayout(settings)
        self.audio = QCheckBox("Audio saja — audio asli, bukan MP3")
        options_card_layout.addWidget(self.audio)
        self.trim_mode = QCheckBox("Preview && potong video sebelum simpan (butuh FFmpeg)")
        self.trim_mode.setChecked(True)
        self.audio.toggled.connect(lambda checked: self.trim_mode.setEnabled(not checked))
        options_card_layout.addWidget(self.trim_mode)
        options_card_layout.addWidget(label("YouTube: otomatis menggabungkan MP4 HD + M4A bila FFmpeg tersedia di sistem.", "muted", True))
        layout.addWidget(options_card)

        dest_card = QFrame()
        dest_card.setObjectName("card")
        self._shadows.append(add_hard_shadow(dest_card, 5))
        dest_card_layout = QVBoxLayout(dest_card)
        dest_card_layout.setContentsMargins(14, 12, 14, 12)
        dest_card_layout.setSpacing(8)
        dest_card_layout.addWidget(label("04 / FOLDER TUJUAN & AKSI", "section"))
        folder_row = QHBoxLayout()
        self.destination = QLineEdit()
        downloads = QStandardPaths.writableLocation(QStandardPaths.StandardLocation.DownloadLocation)
        self.destination.setText(str((Path(downloads) if downloads else Path.home() / "Downloads") / "BrutalDownloader"))
        self.destination.setAccessibleName("Folder tujuan unduhan")
        self.browse = QPushButton("Pilih folder")
        self.browse.clicked.connect(self.choose_folder)
        folder_row.addWidget(self.destination, 1)
        folder_row.addWidget(self.browse)
        dest_card_layout.addLayout(folder_row)
        self.selection = label("Belum ada media. Inspeksi URL terlebih dahulu.", "muted", True)
        dest_card_layout.addWidget(self.selection)
        actions = QHBoxLayout()
        self.inspect = QPushButton("1. Inspeksi")
        self.inspect.setObjectName("pop")
        self.choose = QPushButton("Pilih media")
        self.download = QPushButton("2. Unduh")
        self.download.setObjectName("primary")
        self.inspect.clicked.connect(self.inspect_url)
        self.choose.clicked.connect(self.choose_media)
        self.download.clicked.connect(self.download_selected)
        actions.addWidget(self.inspect)
        actions.addWidget(self.choose)
        actions.addWidget(self.download, 1)
        dest_card_layout.addLayout(actions)
        layout.addWidget(dest_card)
        layout.addStretch()
        scroll.setWidget(form)
        splitter.addWidget(scroll)
        console_panel = QWidget()
        console_layout = QVBoxLayout(console_panel)
        console_layout.setContentsMargins(0, 8, 0, 0)
        console_layout.addWidget(label("SYS_CONSOLE // AKTIVITAS", "section"))
        self.console = QPlainTextEdit()
        self.console.setReadOnly(True)
        self.console.setPlaceholderText("Aktivitas backend akan muncul di sini.")
        self.console.setMinimumHeight(85)
        self.console.setAccessibleName("Konsol aktivitas")
        console_layout.addWidget(self.console)
        splitter.addWidget(console_panel)
        splitter.setSizes([580, 140])
        splitter.setChildrenCollapsible(False)
        self.progress = QProgressBar()
        self.progress.setRange(0, 100)
        self.progress.setValue(0)
        content.addWidget(self.progress)
        self.detail = label("Menunggu URL.", "muted", True)
        content.addWidget(self.detail)
        footer = QHBoxLayout()
        self.status = label("SIAP", "status")
        self.status.setSizePolicy(QSizePolicy.Policy.Maximum, QSizePolicy.Policy.Preferred)
        self.cancel_button = QPushButton("Batalkan")
        self.cancel_button.setObjectName("cancel")
        self.cancel_button.clicked.connect(self.cancel_work)
        self.open_button = QPushButton("Buka tujuan")
        self.open_button.clicked.connect(self.open_destination)
        footer.addWidget(self.status)
        footer.addStretch()
        footer.addWidget(self.cancel_button)
        footer.addWidget(self.open_button)
        content.addLayout(footer)
        self.url.textChanged.connect(self.invalidate_inspection)
        self.platform.currentIndexChanged.connect(self.invalidate_inspection)
        self.quality_group.buttonClicked.connect(self.invalidate_inspection)
        self.audio.toggled.connect(self.invalidate_inspection)

    def resizeEvent(self, event: Any) -> None:
        if hasattr(self, "sidebar"):
            self.sidebar.setVisible(self.width() >= 980)
        super().resizeEvent(event)

    def apply_theme(self, dark: bool, persist: bool = True) -> None:
        self._dark_mode = bool(dark)
        app = QApplication.instance()
        if app is not None:
            app.setStyleSheet(DARK_STYLE if self._dark_mode else STYLE)
        shadow_color = QColor("#000000") if self._dark_mode else QColor("#111111")
        for shadow in self._shadows:
            shadow.setColor(shadow_color)
        self.theme_button.setText("Mode Terang" if self._dark_mode else "Mode Gelap")
        if persist:
            self._settings.setValue("dark_mode", self._dark_mode)

    @Slot()
    def toggle_theme(self) -> None:
        self.apply_theme(not self._dark_mode)

    @Slot()
    def paste_url(self) -> None:
        text = QApplication.clipboard().text().strip()
        self.url.setText(text)
        if text and self.is_url_downloaded(text):
            self.append_log(f"Info: Link ini sudah pernah diunduh sebelumnya ({text}).")
            self.detail.setText("Info: Link ini sudah pernah diunduh sebelumnya.")

    @Slot()
    def choose_folder(self) -> None:
        folder = QFileDialog.getExistingDirectory(self, "Pilih folder tujuan", self.destination.text())
        if folder:
            self.destination.setText(folder)

    def options(self) -> dict[str, Any]:
        url = self.url.text().strip()
        try:
            parsed = urlsplit(url)
            valid = parsed.scheme.lower() in ("http", "https") and bool(parsed.hostname) and not any(c.isspace() or c == "\\" or ord(c) < 32 or ord(c) == 127 for c in url)
            if parsed.username is not None or parsed.password is not None:
                valid = False
            _ = parsed.port  # Validate malformed ports before starting a worker.
        except ValueError:
            valid = False
        if not valid:
            raise ValueError("Masukkan URL HTTP/HTTPS yang valid tanpa kredensial atau spasi.")
        folder = self.destination.text().strip()
        if not folder:
            raise ValueError("Pilih folder tujuan terlebih dahulu.")
        if "\x00" in folder:
            raise ValueError("Folder tujuan tidak valid.")
        return {
            "url": url,
            "destination": Path(folder).expanduser(),
            "platform": self.platform.currentData(),
            "quality": self.quality_group.checkedButton().text(),
            "audio_only": self.audio.isChecked(),
        }

    def validated_options(self) -> dict[str, Any] | None:
        try:
            return self.options()
        except (ValueError, OSError) as exc:
            QMessageBox.warning(self, "Periksa input", clean_message(exc))
            return None

    def is_url_downloaded(self, raw_url: str) -> bool:
        normalized = normalize_download_url(raw_url)
        return bool(normalized) and normalized in self._downloaded_urls

    def record_downloaded_url(self, raw_url: str, persist: bool = True) -> None:
        normalized = normalize_download_url(raw_url)
        if not normalized:
            return
        updated = [entry for entry in self._downloaded_urls if entry != normalized]
        updated.append(normalized)
        self._downloaded_urls = updated[-_MAX_DOWNLOAD_HISTORY:]
        if persist:
            self._settings.setValue("downloaded_urls", self._downloaded_urls)

    def ask_redownload(self, raw_url: str) -> bool:
        box = QMessageBox(self)
        box.setIcon(QMessageBox.Icon.Question)
        box.setWindowTitle("Link Sudah Pernah Diunduh")
        box.setText(
            f"Link ini sama dengan yang sudah pernah diunduh sebelumnya:\n\n{raw_url}\n\n"
            "Apakah Anda ingin mendownload lagi?"
        )
        yes_btn = box.addButton("Download Lagi", QMessageBox.ButtonRole.AcceptRole)
        no_btn = box.addButton("Batal", QMessageBox.ButtonRole.RejectRole)
        box.setDefaultButton(no_btn)
        box.exec()
        return box.clickedButton() is yes_btn

    def _confirm_duplicate_url(self, raw_url: str) -> bool:
        if not self.is_url_downloaded(raw_url):
            return True
        normalized = normalize_download_url(raw_url)
        if self._confirmed_duplicate_url == normalized:
            return True
        if self.ask_redownload(raw_url):
            self._confirmed_duplicate_url = normalized
            return True
        self.append_log("Unduhan dibatalkan: link sudah pernah diunduh.")
        self.detail.setText("Link sudah pernah diunduh. Unduhan dibatalkan.")
        return False

    @Slot()
    def invalidate_inspection(self) -> None:
        self._items = []
        self._selected = []
        self._inspected = None
        self._confirmed_duplicate_url = None
        self.selection.setText("Pengaturan berubah. Inspeksi URL untuk memperbarui media.")
        self._update_controls()

    @Slot()
    def inspect_url(self) -> None:
        if self._thread is not None:
            return
        values = self.validated_options()
        if values is not None:
            if not self._confirm_duplicate_url(values["url"]):
                return
            confirmed = normalize_download_url(values["url"])
            self.invalidate_inspection()
            self._confirmed_duplicate_url = confirmed
            self._inspected = values.copy()
            self.start_work("inspect", values, [])

    @Slot()
    def choose_media(self) -> None:
        if not self._items or self._thread is not None or self._closing:
            return
        dialog = MediaSelectionDialog(self._items, self._selected or self._items, self)
        if dialog.exec() == QDialog.DialogCode.Accepted and not self._closing:
            self._selected = dialog.selected_items()
        self.selection.setText(f"{len(self._selected)} dari {len(self._items)} media dipilih. Klik Unduh untuk menyimpan.")
        self._update_controls()

    @Slot()
    def download_selected(self) -> None:
        if self._thread is not None or not self._selected:
            return
        values = self.validated_options()
        if values is None:
            return
        if self._inspected is None or any(values[key] != self._inspected[key] for key in ("url", "platform", "quality", "audio_only")):
            self.invalidate_inspection()
            QMessageBox.information(self, "Inspeksi ulang", "Pengaturan media berubah. Inspeksi URL kembali sebelum mengunduh.")
            return
        if not self._confirm_duplicate_url(values["url"]):
            return
        if self.trim_mode.isChecked() and not values["audio_only"] and any(getattr(item, "kind", "") == "video" for item in self._selected):
            self._cleanup_trim_staging()
            self._trim_final_destination = values["destination"]
            self._trim_source_url = values["url"]
            self._trim_queue = []
            self._trim_saved_paths = []
            self._trim_cancelled_count = 0
            self._trim_staging_dir = tempfile.TemporaryDirectory(prefix="brutal-trim-")
            staged_values = dict(values)
            staged_values["destination"] = Path(self._trim_staging_dir.name)
            self.start_work("stage_trim", staged_values, self._selected)
            return
        self.start_work("download", values, self._selected)

    def _cleanup_trim_staging(self) -> None:
        if self._trim_staging_dir is not None:
            try:
                self._trim_staging_dir.cleanup()
            except OSError:
                pass
            self._trim_staging_dir = None

    def open_trim_dialog(self, video_path: Path) -> tuple[str, int, int, int]:
        dialog = VideoTrimDialog(video_path, self)
        if dialog.exec() == QDialog.DialogCode.Accepted:
            return dialog.choice, dialog.start_ms, dialog.end_ms, dialog.duration_ms
        return "cancel", 0, 0, 0

    def _finish_trim_batch(self) -> None:
        saved = list(self._trim_saved_paths)
        cancelled = self._trim_cancelled_count
        source_url = self._trim_source_url or self.url.text().strip()
        self._trim_queue = []
        self._trim_saved_paths = []
        self._trim_cancelled_count = 0
        self._trim_final_destination = None
        self._cleanup_trim_staging()
        self.progress.setValue(100 if saved else 0)
        if saved:
            self.status.setText("SELESAI")
            self.detail.setText(f"{len(saved)} file tersimpan.")
            for path in saved:
                self.append_log(f"Tersimpan: {path}")
            self.append_log(self.detail.text())
            self.record_downloaded_url(source_url)
            self._confirmed_duplicate_url = None
        elif cancelled > 0:
            self.status.setText("DIBATALKAN")
            self.detail.setText("Penyimpanan video dibatalkan pada pratinjau potong.")
            self.append_log(self.detail.text())
        else:
            self.status.setText("TANPA FILE")
            self.detail.setText("Backend tidak mengembalikan file tersimpan.")
        self._update_controls()

    def _process_next_trim(self) -> None:
        engine = importlib.import_module("engine")
        final_dest = self._trim_final_destination or self.validated_options()["destination"]
        while self._trim_queue and not self._closing:
            video_path = self._trim_queue.pop(0)
            choice, start_ms, end_ms, duration_ms = self.open_trim_dialog(video_path)
            if choice == "cancel":
                self._trim_cancelled_count += 1
                self.append_log(f"Dibatalkan: {video_path.name}")
                continue
            full_clip = choice == "full" or (duration_ms > 0 and start_ms <= 50 and end_ms >= duration_ms - 50)
            if full_clip:
                published = engine.publish_staged_file(
                    video_path, final_dest, video_path.stem, video_path.suffix.lstrip("."), self._cancel
                )
                self._trim_saved_paths.append(published)
                continue
            self.start_work(
                "trim",
                {
                    "input_path": video_path,
                    "output_dir": final_dest,
                    "start_ms": start_ms,
                    "end_ms": end_ms,
                    "title": f"{video_path.stem}_trim",
                    "destination": final_dest,
                },
                [],
            )
            return
        self._finish_trim_batch()

    def start_work(self, operation: str, values: dict[str, Any], items: list[Any]) -> None:
        self._operation = operation
        self._result = None
        self._failure = None
        self._cancel = threading.Event()
        self._last_destination = values["destination"]
        thread = QThread(self)
        worker = Worker(operation, values, items, self._cancel)
        self._thread = thread
        self._worker = worker
        worker.moveToThread(thread)
        thread.started.connect(worker.run)
        worker.result.connect(self.receive_result)
        worker.failed.connect(self.receive_failure)
        worker.log.connect(self.append_log)
        worker.progress.connect(self.update_progress)
        worker.finished.connect(thread.quit)
        worker.finished.connect(worker.deleteLater)
        thread.finished.connect(self.work_finished)
        thread.finished.connect(thread.deleteLater)
        self.progress.setRange(0, 0)
        self.status.setText("INSPEKSI" if operation == "inspect" else "MENGUNDUH")
        self.detail.setText("Memeriksa media…" if operation == "inspect" else "Mengunduh media terpilih…")
        self.append_log("--- Inspeksi dimulai ---" if operation == "inspect" else f"--- Unduh {len(items)} media ---")
        self._update_controls()
        thread.start()

    @Slot(object)
    def receive_result(self, result: Any) -> None:
        self._result = result

    @Slot(str, bool)
    def receive_failure(self, message: str, cancelled: bool) -> None:
        self._failure = (message, cancelled)

    @Slot(int, str)
    def update_progress(self, percent: int, message: str) -> None:
        if percent < 0:
            self.progress.setRange(0, 0)
        else:
            self.progress.setRange(0, 100)
            self.progress.setValue(max(0, min(100, percent)))
        self.detail.setText(clean_message(message))

    @Slot(str)
    def append_log(self, message: str) -> None:
        self.console.appendPlainText(clean_message(message))
        bar = self.console.verticalScrollBar()
        bar.setValue(bar.maximum())

    @Slot()
    def work_finished(self) -> None:
        # This slot runs only after QThread.finished; never drop a running thread.
        self._thread = None
        self._worker = None
        self.progress.setRange(0, 100)
        self._update_controls()
        if self._closing:
            QTimer.singleShot(0, self.close)
            return
        if self._failure is not None or self._cancel.is_set():
            message, cancelled = self._failure or ("Operasi dibatalkan.", True)
            self.status.setText("DIBATALKAN" if cancelled else "GAGAL")
            self.detail.setText(message)
            self.progress.setValue(0)
            self.append_log(message)
            if self._operation in ("stage_trim", "trim"):
                self._cleanup_trim_staging()
                self._trim_queue = []
            if not cancelled:
                QMessageBox.warning(self, "Operasi gagal", message)
            return
        if self._operation == "inspect":
            self._items = list(self._result or [])
            self._selected = []
            self.progress.setValue(0)
            self.status.setText("TERINSPEKSI")
            self.detail.setText(f"Ditemukan {len(self._items)} media.")
            self.append_log(self.detail.text())
            if self._items:
                self.choose_media()
            else:
                self.selection.setText("Tidak ada media yang dapat diunduh dari URL ini.")
                QMessageBox.information(self, "Media tidak ditemukan", self.selection.text())
        elif self._operation == "stage_trim":
            staged_paths = list(self._result or [])
            engine = importlib.import_module("engine")
            final_dest = self._trim_final_destination or Path(self.destination.text().strip())
            video_exts = {".mp4", ".webm", ".mkv", ".avi", ".mov", ".ogv"}
            for path in staged_paths:
                if Path(path).suffix.lower() in video_exts:
                    self._trim_queue.append(Path(path))
                else:
                    published = engine.publish_staged_file(
                        Path(path), final_dest, Path(path).stem, Path(path).suffix.lstrip("."), self._cancel
                    )
                    self._trim_saved_paths.append(published)
            self._process_next_trim()
            return
        elif self._operation == "trim":
            self._trim_saved_paths.extend(list(self._result or []))
            self._process_next_trim()
            return
        else:
            paths = list(self._result or [])
            self.progress.setValue(100 if paths else 0)
            self.status.setText("SELESAI" if paths else "TANPA FILE")
            self.detail.setText(f"{len(paths)} file tersimpan." if paths else "Backend tidak mengembalikan file tersimpan.")
            for path in paths:
                self.append_log(f"Tersimpan: {path}")
            self.append_log(self.detail.text())
            if paths:
                source_url = self._inspected["url"] if self._inspected else self.url.text().strip()
                self.record_downloaded_url(source_url)
                self._confirmed_duplicate_url = None
        self._update_controls()

    def _update_controls(self) -> None:
        busy = self._thread is not None
        for widget in (self.url, self.paste, self.clear, self.platform, self.quality,
                       self.audio, self.destination, self.browse, self.inspect):
            widget.setEnabled(not busy and not self._closing)
        self.trim_mode.setEnabled(not busy and not self.audio.isChecked() and not self._closing)
        self.choose.setEnabled(not busy and bool(self._items) and not self._closing)
        self.download.setEnabled(not busy and bool(self._selected) and not self._closing)
        self.cancel_button.setEnabled(busy and not self._cancel.is_set())
        self.open_button.setEnabled(not self._closing)

    @Slot()
    def cancel_work(self) -> None:
        if self._thread is not None:
            self._cancel.set()
            self.status.setText("MEMBATALKAN")
            self.detail.setText("Menunggu backend berhenti dengan aman…")
            self.append_log("Pembatalan diminta; operasi jaringan yang aktif mungkin perlu waktu untuk berhenti.")
            self._update_controls()

    @Slot()
    def open_destination(self) -> None:
        destination = self._last_destination
        if self._thread is None:
            text = self.destination.text().strip()
            if not text:
                QMessageBox.warning(self, "Folder tujuan", "Pilih folder tujuan terlebih dahulu.")
                return
            destination = Path(text).expanduser()
        if destination is not None and not QDesktopServices.openUrl(QUrl.fromLocalFile(str(destination.absolute()))):
            QMessageBox.warning(self, "Folder tujuan", "Folder tidak dapat dibuka. Folder dibuat saat unduhan dimulai.")

    @Slot()
    def show_about(self) -> None:
        availability = []
        for name in ("engine", "yt_dlp", "requests"):
            try:
                present = importlib.util.find_spec(name) is not None
            except (ImportError, ValueError):
                present = False
            availability.append(f"{name}: {'tersedia' if present else 'tidak terdeteksi'}")
        box = QMessageBox(self)
        box.setWindowTitle("Tentang Brutal Downloader")
        box.setTextFormat(Qt.TextFormat.PlainText)
        box.setText("BRUTAL DOWNLOADER\n\n"
                    "Inspeksi dan unduhan mengakses jaringan. URL dapat dikirim ke resolver pihak ketiga "
                    "SnapSave / curl-x / TwitterVideoDownloader; kebijakan privasi dan batas layanan mereka berlaku. "
                    "Jangan masukkan URL privat atau URL bertoken sensitif.\n\n"
                    "Backend memakai sumber langsung atau yt-dlp, sesuai platform dan dependensi. "
                    "Deteksi modul bukan jaminan layanan tersedia.\n\n"
                    "Audio saja menyimpan format audio asli yang tersedia, bukan konversi MP3. "
                    "YouTube hanya memakai kualitas gabungan yang tersedia; tidak menjanjikan ffmpeg.\n\n"
                    "Dependensi lokal (pemeriksaan tanpa jaringan):\nPySide6: tersedia\n" + "\n".join(availability))
        box.exec()

    def closeEvent(self, event: QCloseEvent) -> None:
        if self._thread is not None:
            event.ignore()
            self._closing = True
            self.cancel_work()
            self.detail.setText("Menutup setelah worker berhenti. Pembatalan sedang diproses…")
            return
        self._cleanup_trim_staging()
        event.accept()


def main() -> int:
    if "--check-backend" in sys.argv:
        # Offline check of modules loaded dynamically by the frozen application.
        try:
            importlib.import_module("engine")
            ytdlp = importlib.import_module("yt_dlp")
            with ytdlp.YoutubeDL({"quiet": True, "cachedir": False}) as downloader:
                downloader.get_info_extractor("Youtube")
            return 0
        except Exception:
            return 1
    smoke = "--smoke-test" in sys.argv
    app = QApplication([sys.argv[0]])
    app.setApplicationName("Brutal Downloader")
    app.setFont(QFont("Consolas", 10))
    app.setStyleSheet(STYLE)
    window = MainWindow()
    window.show()
    if smoke:
        # No inspection, clipboard read, directory creation, or backend import.
        QTimer.singleShot(120, window.close)
        QTimer.singleShot(1200, app.quit)
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
