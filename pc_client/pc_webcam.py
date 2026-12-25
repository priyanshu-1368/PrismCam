"""
PrismCam Studio v3.1 PC Client entry point (Installed Windows App).
Sets Windows AppUserModelID and requests a portable OpenGL 2.1 Compatibility
surface BEFORE creating QApplication for zero-issue GPU shader rendering.
"""

from __future__ import annotations

import sys

from system_utils import set_windows_app_id

set_windows_app_id()

from PySide6.QtGui import QSurfaceFormat
from PySide6.QtWidgets import QApplication

from main_window import PrismCamMainWindow, load_prismcam_icon


def main() -> int:
    fmt = QSurfaceFormat()
    fmt.setVersion(2, 1)
    fmt.setProfile(QSurfaceFormat.CompatibilityProfile)
    fmt.setSwapBehavior(QSurfaceFormat.DoubleBuffer)
    fmt.setSwapInterval(0)  # Zero VSync wait penalty
    QSurfaceFormat.setDefaultFormat(fmt)

    app = QApplication(sys.argv)
    app.setApplicationName("PrismCam Studio")
    app.setOrganizationName("PrismCam")

    icon = load_prismcam_icon()
    if not icon.isNull():
        app.setWindowIcon(icon)

    window = PrismCamMainWindow()
    window.show()
    return app.exec()


if __name__ == "__main__":
    raise SystemExit(main())
