"""
PrismCam Studio PC Client entry point (Portable PySide6 application).
Sets the Windows AppUserModelID BEFORE QApplication initializes so the taskbar,
title bar, dialogs, and system tray all display the synced PrismCam Android icon.
"""

from __future__ import annotations

import sys

from system_utils import set_windows_app_id

# Must execute BEFORE creating QApplication for Windows taskbar icon grouping/display
set_windows_app_id()

from PySide6.QtWidgets import QApplication

from main_window import PrismCamMainWindow, load_prismcam_icon


def main() -> int:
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
