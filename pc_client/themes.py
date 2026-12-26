"""
Unified 10-Theme Engine for PrismCam v2.5 (100% synced with Android PrismThemeId).
Default Theme: "Prism Lime".
Strict contrast rule: Bright accents always pair with dark #0B0D0C AccentText.
"""

from __future__ import annotations

DEFAULT_THEME = "Prism Lime"

THEMES: dict[str, dict[str, str]] = {
    "Prism Lime": {
        "bg": "#0B0D0C",
        "chrome": "#111413",
        "panel": "#151817",
        "sidebar": "#101312",
        "input": "#0E1110",
        "border": "#262B29",
        "hover": "#1F2422",
        "accent": "#A3E635",
        "accent_hover": "#B5EE55",
        "accent_text": "#0B0D0C",
        "group_title": "#A3E635",
        "danger": "#EF4444",
        "danger_hover": "#DC2626",
        "text": "#F8FAFC",
        "muted": "#94A3B8",
    },
    "Rachni Cyan": {
        "bg": "#1E2022",
        "chrome": "#242629",
        "panel": "#2B2E31",
        "sidebar": "#1C1E20",
        "input": "#1A1C1E",
        "border": "#3A3E43",
        "hover": "#35393E",
        "accent": "#00BCD4",
        "accent_hover": "#26C6DA",
        "accent_text": "#0B0D0C",
        "group_title": "#D84A7E",
        "danger": "#E91E63",
        "danger_hover": "#D81B60",
        "text": "#F1F5F9",
        "muted": "#A0A8B0",
    },
    "AMOLED Pitch": {
        "bg": "#000000",
        "chrome": "#070809",
        "panel": "#0D0F10",
        "sidebar": "#050607",
        "input": "#08090A",
        "border": "#222528",
        "hover": "#171A1D",
        "accent": "#E2E8F0",
        "accent_hover": "#FFFFFF",
        "accent_text": "#0B0D0C",
        "group_title": "#E2E8F0",
        "danger": "#EF4444",
        "danger_hover": "#DC2626",
        "text": "#F8FAFC",
        "muted": "#94A3B8",
    },
    "Crimson Studio": {
        "bg": "#110D0E",
        "chrome": "#161113",
        "panel": "#1C1517",
        "sidebar": "#130E10",
        "input": "#120D0E",
        "border": "#33262A",
        "hover": "#281E21",
        "accent": "#EF4444",
        "accent_hover": "#F87171",
        "accent_text": "#FFFFFF",
        "group_title": "#EF4444",
        "danger": "#DC2626",
        "danger_hover": "#B91C1C",
        "text": "#F8FAFC",
        "muted": "#A1969A",
    },
    "Cobalt Pro": {
        "bg": "#0B101B",
        "chrome": "#0F1524",
        "panel": "#131B2E",
        "sidebar": "#0D1320",
        "input": "#0C121E",
        "border": "#243252",
        "hover": "#1B2640",
        "accent": "#3B82F6",
        "accent_hover": "#60A5FA",
        "accent_text": "#FFFFFF",
        "group_title": "#60A5FA",
        "danger": "#EF4444",
        "danger_hover": "#DC2626",
        "text": "#F8FAFC",
        "muted": "#94A3B8",
    },
    "Amber Cinema": {
        "bg": "#12100C",
        "chrome": "#171410",
        "panel": "#1C1914",
        "sidebar": "#14110D",
        "input": "#13100C",
        "border": "#332D22",
        "hover": "#28231B",
        "accent": "#F59E0B",
        "accent_hover": "#FBBF24",
        "accent_text": "#0B0D0C",
        "group_title": "#F59E0B",
        "danger": "#EF4444",
        "danger_hover": "#DC2626",
        "text": "#F8FAFC",
        "muted": "#A69E90",
    },
    "Ultraviolet": {
        "bg": "#0F0B16",
        "chrome": "#140F1E",
        "panel": "#191326",
        "sidebar": "#110D19",
        "input": "#100C18",
        "border": "#2F2447",
        "hover": "#241B36",
        "accent": "#A855F7",
        "accent_hover": "#C084FC",
        "accent_text": "#FFFFFF",
        "group_title": "#C084FC",
        "danger": "#EF4444",
        "danger_hover": "#DC2626",
        "text": "#F8FAFC",
        "muted": "#A599B8",
    },
    "Emerald Matrix": {
        "bg": "#09110E",
        "chrome": "#0D1713",
        "panel": "#111E19",
        "sidebar": "#0A130F",
        "input": "#09120E",
        "border": "#1E362C",
        "hover": "#172A22",
        "accent": "#10B981",
        "accent_hover": "#34D399",
        "accent_text": "#0B0D0C",
        "group_title": "#10B981",
        "danger": "#EF4444",
        "danger_hover": "#DC2626",
        "text": "#F8FAFC",
        "muted": "#92A8A0",
    },
    "Nordic Frost": {
        "bg": "#1F242D",
        "chrome": "#242A34",
        "panel": "#2A303C",
        "sidebar": "#212630",
        "input": "#1E222B",
        "border": "#3B4352",
        "hover": "#343B48",
        "accent": "#88C0D0",
        "accent_hover": "#9CD0DE",
        "accent_text": "#0B0D0C",
        "group_title": "#88C0D0",
        "danger": "#BF616A",
        "danger_hover": "#D0727B",
        "text": "#ECEFF4",
        "muted": "#A3B1C6",
    },
    "Sakura Dark": {
        "bg": "#130D11",
        "chrome": "#181116",
        "panel": "#1E151B",
        "sidebar": "#150E13",
        "input": "#140D12",
        "border": "#362430",
        "hover": "#2B1D26",
        "accent": "#F43F5E",
        "accent_hover": "#FB7185",
        "accent_text": "#FFFFFF",
        "group_title": "#FB7185",
        "danger": "#E11D48",
        "danger_hover": "#BE123C",
        "text": "#F8FAFC",
        "muted": "#B39AA8",
    },
}

THEME_NAMES: list[str] = list(THEMES.keys())


def get_theme_palette(theme_name: str) -> dict[str, str]:
    if theme_name == "Rachni":
        return THEMES["Rachni Cyan"]
    return THEMES.get(theme_name, THEMES[DEFAULT_THEME])


def build_stylesheet(theme_name: str) -> str:
    t = get_theme_palette(theme_name)
    return f"""
        QMainWindow, QDialog {{
            background-color: {t["bg"]};
            color: {t["text"]};
            font-family: "Segoe UI", "Inter", sans-serif;
            font-size: 12px;
        }}
        QWidget {{
            color: {t["text"]};
            font-family: "Segoe UI", "Inter", sans-serif;
        }}
        QMenuBar {{
            background-color: {t["chrome"]};
            color: {t["text"]};
            border-bottom: 1px solid {t["border"]};
            padding: 0px;
        }}
        QMenuBar::item {{
            background: transparent;
            padding: 5px 12px;
        }}
        QMenuBar::item:selected, QMenuBar::item:pressed {{
            background-color: {t["accent"]};
            color: {t["accent_text"]};
            font-weight: 600;
        }}
        QMenu {{
            background-color: {t["chrome"]};
            border: 1px solid {t["border"]};
            padding: 4px;
        }}
        QMenu::item {{
            padding: 6px 28px 6px 14px;
            border-radius: 4px;
        }}
        QMenu::item:selected {{
            background-color: {t["accent"]};
            color: {t["accent_text"]};
            font-weight: 600;
        }}
        QMenu::separator {{
            height: 1px;
            background: {t["border"]};
            margin: 4px 6px;
        }}
        QFrame#DockFrame {{
            background-color: {t["panel"]};
            border: 1px solid {t["border"]};
            border-radius: 4px;
        }}
        QFrame#ToolbarFrame {{
            background-color: {t["chrome"]};
            border-top: 1px solid {t["border"]};
            border-bottom: 1px solid {t["border"]};
        }}
        QFrame#DockHeaderBar {{
            background-color: {t["chrome"]};
            border-bottom: 1px solid {t["border"]};
        }}
        QLabel#DockHeaderTitle {{
            color: {t["text"]};
            font-size: 11px;
            font-weight: 600;
            padding: 0px 4px;
        }}
        QWidget#SidebarFrame {{
            background-color: {t["sidebar"]};
            border-right: 1px solid {t["border"]};
        }}
        QListWidget#SettingsNav {{
            background-color: {t["sidebar"]};
            border: none;
            outline: none;
            font-size: 12px;
        }}
        QListWidget#SettingsNav::item {{
            padding: 10px 14px;
            border-radius: 0px;
            color: {t["text"]};
        }}
        QListWidget#SettingsNav::item:hover {{
            background-color: {t["hover"]};
        }}
        QListWidget#SettingsNav::item:selected {{
            background-color: {t["accent"]};
            color: {t["accent_text"]};
            font-weight: 700;
        }}
        QPushButton {{
            background-color: #232726;
            border: 1px solid #3A403E;
            border-radius: 6px;
            color: #E5E7EB;
            padding: 6px 14px;
            font-weight: 500;
            min-height: 20px;
        }}
        QPushButton:hover {{
            border-color: {t["accent"]};
            background-color: {t["hover"]};
            color: {t["text"]};
        }}
        QPushButton#SecondaryButton {{
            background-color: #232726;
            border: 1px solid #3A403E;
            border-radius: 6px;
            color: #E5E7EB;
            font-weight: 600;
            min-width: 88px;
            min-height: 34px;
            padding: 0px 16px;
        }}
        QPushButton#SecondaryButton:hover {{
            background-color: #2F3533;
            border-color: {t["accent"]};
            color: #FFFFFF;
        }}
        QPushButton#ToolbarButton {{
            background: transparent;
            border: 1px solid transparent;
            border-radius: 6px;
            padding: 2px 10px;
            min-height: 0px;
            min-width: 0px;
            font-weight: 500;
            color: {t["text"]};
        }}
        QPushButton#ToolbarButton:hover {{
            background-color: {t["hover"]};
            border-color: {t["border"]};
        }}
        QPushButton#ToolbarButton:checked {{
            background-color: {t["hover"]};
            border-color: {t["accent"]};
            color: {t["accent"]};
        }}
        QPushButton#AccentButton {{
            background-color: {t["accent"]};
            border: 1px solid {t["accent"]};
            color: {t["accent_text"]};
            font-weight: 700;
            border-radius: 6px;
            padding: 2px 14px;
            min-height: 0px;
            min-width: 0px;
        }}
        QPushButton#AccentButton:hover {{
            background-color: {t["accent_hover"]};
            border-color: {t["accent_hover"]};
        }}
        QPushButton#PrimaryDialogButton {{
            background-color: {t["accent"]};
            border: 1px solid {t["accent"]};
            color: {t["accent_text"]};
            font-weight: 700;
            border-radius: 6px;
            min-width: 88px;
            min-height: 34px;
            padding: 0px 16px;
        }}
        QPushButton#PrimaryDialogButton:hover {{
            background-color: {t["accent_hover"]};
        }}
        QPushButton#StopButton {{
            background-color: {t["danger"]};
            border: 1px solid {t["danger"]};
            color: #FFFFFF;
            font-weight: 700;
            border-radius: 6px;
            padding: 2px 14px;
            min-height: 0px;
            min-width: 0px;
        }}
        QPushButton#StopButton:hover {{
            background-color: {t["danger_hover"]};
        }}
        QToolButton {{
            background: transparent;
            border: 1px solid transparent;
            border-radius: 4px;
            padding: 2px 4px;
            color: {t["text"]};
        }}
        QToolButton:hover {{
            background-color: {t["hover"]};
            border-color: {t["border"]};
        }}
        QLineEdit, QSpinBox, QComboBox, QKeySequenceEdit, QPlainTextEdit {{
            background-color: {t["input"]};
            border: 1px solid {t["border"]};
            border-radius: 4px;
            padding: 5px 8px;
            color: {t["text"]};
            selection-background-color: {t["accent"]};
            selection-color: {t["accent_text"]};
        }}
        QLineEdit:focus, QSpinBox:focus, QComboBox:focus, QKeySequenceEdit:focus {{
            border-color: {t["accent"]};
        }}
        QComboBox::drop-down {{
            border: none;
            width: 22px;
        }}
        QComboBox QAbstractItemView {{
            background-color: {t["chrome"]};
            border: 1px solid {t["border"]};
            selection-background-color: {t["accent"]};
            selection-color: {t["accent_text"]};
        }}
        QListWidget {{
            background-color: {t["panel"]};
            border: none;
            outline: none;
            padding: 3px;
        }}
        QListWidget::item {{
            padding: 0px;
            margin: 1px 2px;
            border-radius: 6px;
            border: none;
        }}
        QListWidget::item:hover {{
            background-color: {t["hover"]};
        }}
        QListWidget::item:selected {{
            background-color: {t["hover"]};
            border: none;
            border-left: 3px solid {t["accent"]};
            border-radius: 6px;
        }}
        QSlider::groove:horizontal {{
            height: 4px;
            background: #111315;
            border-radius: 2px;
        }}
        QSlider::sub-page:horizontal {{
            background: {t["accent"]};
            border-radius: 2px;
        }}
        QSlider::handle:horizontal {{
            width: 12px;
            height: 14px;
            margin: -5px 0;
            border-radius: 3px;
            background: #E2E8F0;
            border: 1px solid {t["border"]};
        }}
        QSlider::handle:horizontal:hover {{
            background: #FFFFFF;
        }}
        QCheckBox {{
            spacing: 8px;
        }}
        QCheckBox::indicator {{
            width: 15px;
            height: 15px;
            border: 1px solid {t["muted"]};
            border-radius: 3px;
            background: {t["input"]};
        }}
        QCheckBox::indicator:checked {{
            background-color: {t["accent"]};
            border-color: {t["accent"]};
        }}
        QGroupBox {{
            border: 1px solid {t["border"]};
            border-radius: 6px;
            margin-top: 12px;
            padding: 14px 12px 12px 12px;
            font-weight: 700;
            color: {t["group_title"]};
        }}
        QGroupBox::title {{
            subcontrol-origin: margin;
            left: 12px;
            padding: 0 6px;
            color: {t["group_title"]};
        }}
        QStatusBar {{
            background-color: {t["chrome"]};
            border-top: 1px solid {t["border"]};
            color: {t["text"]};
            font-size: 11px;
        }}
        QSplitter::handle {{
            background-color: {t["bg"]};
        }}
        QSplitter::handle:horizontal {{
            width: 5px;
        }}
        QSplitter::handle:vertical {{
            height: 5px;
        }}
        QScrollArea {{
            background: transparent;
            border: none;
        }}
        QScrollBar:vertical {{
            background: {t["panel"]};
            width: 10px;
        }}
        QScrollBar::handle:vertical {{
            background: {t["border"]};
            border-radius: 4px;
            min-height: 20px;
        }}
        QScrollBar::add-line:vertical, QScrollBar::sub-line:vertical {{
            height: 0px;
        }}
        QDockWidget {{
            color: {t["text"]};
            font-weight: 600;
            titlebar-close-icon: none;
        }}
        QDockWidget::title {{
            background-color: {t["chrome"]};
            border-bottom: 1px solid {t["border"]};
            padding: 6px 8px;
        }}
        QFrame#RemoteCard {{
            background-color: {t["panel"]};
            border: 1px solid {t["border"]};
            border-radius: 6px;
        }}
    """
