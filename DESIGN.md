# Ghostty (ghostty-termux) Design Guide

This document defines the visual, configuration, theming, and interaction design for the Android Ghostty client (`ghostty-termux`).

## Visual Identity

- **App Name**: `Ghostty` (`manifestPlaceholders.TERMUX_APP_NAME` and `app/src/main/res/values/strings.xml`).
- **Launcher Icons**: Custom adaptive icons and mipmaps (`mdpi`–`xxxhdpi`, plus `drawable-nodpi/ic_launcher_foreground.png`).
- **Default Palette & Typography**:
  - `DEFAULT_BACKGROUND`: `#282C34`
  - `DEFAULT_SURFACE_DARK`: `#21252B`
  - `DEFAULT_FOREGROUND`: `#FFFFFF`
  - `DEFAULT_CURSOR_COLOR`: `#FFFFFF`
  - `DEFAULT_FONT_SIZE`: `13.0f`
  - `DEFAULT_BACKGROUND_OPACITY`: `1.0f`
  - `DEFAULT_SCROLLBACK_LIMIT`: `10000`
  - Fallback typeface: `Typeface.MONOSPACE` (variants derived for normal, bold, italic, bold-italic).

## Configuration Model (`GhosttyConfig`)

- **Config path**: `$XDG_CONFIG_HOME/ghostty/config`, falling back to `$HOME/.config/ghostty/config` (or `TermuxConstants.TERMUX_HOME_DIR_PATH`).
- **Theme lookup order**:
  1. User themes dir (`$XDG_CONFIG_HOME/ghostty/themes/<name>` or `$HOME/.config/ghostty/themes/<name>`)
  2. Bundled APK assets (`assets/ghostty/themes/<name>`)
  - Theme names containing `..`, `/`, or `\` are rejected to prevent path traversal.
- **Merge precedence**: `~/.termux/colors.properties` (if present) supplies base colors (`background`, `foreground`, `cursor`, `color0`..`color255`); Ghostty theme values and explicit keys in `config` override them.
- **Dark/light theme syntax**: Supports Ghostty theme resolution with `isDarkMode` context from `Configuration.UI_MODE_NIGHT_MASK`.

### Supported Config Keys

| Key | Type / Values | Default |
|---|---|---|
| `theme` | Theme name (or light/dark spec) | `null` |
| `font-family` | String | `null` |
| `font-size` | Positive float | `13.0` |
| `background` | Color hex | `#282C34` |
| `foreground` | Color hex | `#FFFFFF` |
| `cursor-color` | Color hex | `#FFFFFF` |
| `cursor-style` | `block`, `bar`, `underline` | `block` |
| `cursor-style-blink` | Boolean | `null` (use VT state) |
| `selection-background` | Color hex | `null` |
| `selection-foreground` | Color hex | `null` |
| `palette` | `<index>=<color>` | Theme / VT palette |
| `scrollback-limit` | Integer | `10000` |
| `window-padding-x` | Integer (px) | `0` |
| `window-padding-y` | Integer (px) | `0` |
| `background-opacity` | Float `[0.0, 1.0]` | `1.0` |
| `copy-on-select` | Boolean | `false` |

### Bundled Themes (`app/src/main/assets/ghostty/themes/`)

- `Catppuccin Latte`
- `Catppuccin Mocha`
- `Dracula`
- `Gruvbox Dark`
- `Nord`
- `OneHalfDark`
- `Solarized Dark`
- `TokyoNight`

## Rendering Design (`ITerminalRenderer` / `GhosttyCanvasRenderer`)

- **Decoupled renderer contract**: `TerminalView` talks to `ITerminalRenderer` so the current `Canvas` renderer can be replaced by a GLES/Vulkan backend without rewriting view or session logic.
- **Supported attributes**: Full RGB + 256-color palette, bold, italic, faint, inverse, invisible, underline (3-bit style), strikethrough, overline, wide/spacer cells, grapheme clusters, and cursor overrides (`BAR`, `BLOCK`, `UNDERLINE`, `BLOCK_HOLLOW`).
- **Inline graphics**: Kitty graphics protocol rendered as filtered RGBA8888 `Bitmap` placements cached in a `SparseArray<Bitmap>` (64 MiB native storage cap, local file loading disabled).
- **Padding & opacity**: Configurable via `setPadding(paddingX, paddingY)` and clamped `setBackgroundOpacity(0.0f..1.0f)`.

## Onboarding & Bootstrap Flow (`BootstrapBottomSheetDialog`)

First-run setup replaces raw blocking progress dialogs with a non-dismissible 2-page dark `BottomSheetDialog` (`dialog_bootstrap_bottom_sheet.xml`):

- **Page 1 — Environment Setup**: Installs the Termux bootstrap environment with live monospace verbose output inside a scrollable dark log container (`bg_log_container.xml`).
- **Page 2 — Package Update**: Offers optional `pkg` update with live log streaming and clear primary/secondary pill actions (`bg_pill_primary.xml`, `bg_pill_secondary.xml`).
- **Motion & Tactility**:
  - `AutoTransition` (`220ms`, `DecelerateInterpolator`) for layout state changes.
  - Cross-fade + scale icon transitions (`120ms`, `0.75x`).
  - Tactile press scaling on primary/secondary action buttons.
  - 2-dot page indicator (`bootstrap_page_dot_1`, `bootstrap_page_dot_2`).
- **Icons**: Tabler vector icons (`ic_tabler_check`, `ic_tabler_keyboard`, `ic_tabler_package`, `ic_tabler_plus`, `ic_tabler_settings`, `ic_tabler_terminal_2`).

## Live Ghostty Settings & Theme Picker (`GhosttySettingsBottomSheetDialog`)

- Opened by tapping the drawer's settings icon (long-press opens legacy `SettingsActivity`).
- Controls: horizontal theme strip (all 8 bundled + custom `~/.config/ghostty/themes/` entries with bg/fg color swatches), font size slider (`8`–`28` pt), background opacity slider (`30%`–`100%`), cursor style selector (`Block`/`Bar`/`Underline`), font family selector (`Mono`/`Sans`/`Serif`, while `~/.termux/font.ttf` takes precedence if present), Cursor Blink toggle, Copy-on-Select toggle, **Run `~/.termux/boot` on Startup** toggle (default off), **Edit Config** (launches `${EDITOR:-nano}`), and **Termux Settings**.
- Persists changes in place via `GhosttyConfigWriter` and reloads immediately via `checkForFontAndColors()`.
- **Built-in Companion Features**:
  - **Core `Termux:API` CLI** (`$PREFIX/bin/termux-{api-status,clipboard-get,clipboard-set,toast,vibrate,notification,notification-remove,battery-status,volume,brightness,open-url,share}` backed by `libghostty-api.so` + `@<pkg>.api`).
  - **Shortcut Widget** (`GhosttyShortcutWidgetProvider`, 5 rows from `~/.shortcuts/` and `~/.shortcuts/tasks/` with refresh button).
  - **Boot Scripts** (`GhosttyBootRunner`, runs sorted executable files in `~/.termux/boot/` when enabled).
  - **Style fallback**: Long-press "Style" opens Ghostty Settings instead of a dead F-Droid URL when `Termux:Styling` isn't installed.

## Notification Design (`GhosttyNotificationHelper`)

- **Channels**: `"Ghostty Sessions"` (`IMPORTANCE_LOW`, ongoing) and `"Ghostty Alerts"` (`IMPORTANCE_DEFAULT`, auto-cancel).
- **Accent & Icon**: `ic_tabler_terminal_2` with TokyoNight blue (`#7AA2F7`).
- **Ongoing notification**: Compact summary (`"2 sessions · Wake lock off"`), expanded `InboxStyle` listing up to 6 sessions with shortened `~/` cwd, and 3 actions (**Wake Lock**, **New Session**, **Exit**).
- **Alerts**: Bell (throttled to 1 per 3s per session) and session-finished alerts (with exit code) fire only when the app is backgrounded or the screen is off.

## URL & Selection Interaction

- **Copy/Selection**: `TextSelectionCursorController` and `TerminalView.getText()` read directly from `GhosttyTerminalBackend` when active (with single-line right-to-left `x1`/`x2` swap handling).
- **Clickable URLs**: Single-tapping an `http://` or `https://` URL opens it via `Intent.ACTION_VIEW` (enclosing brackets/quotes and trailing punctuation trimmed).
- **Scrollbar Sync**: `TerminalView.computeVerticalScroll*` reads directly from `GhosttyTerminalBackend.getScrollbar(...)`.

## Extra Keys Bar (`ExtraKeysView`)

- **Flat borderless Ghostty style**: Bar and idle keys share the exact active theme background color with zero idle borders or two-tone contrast.
- **Active/locked feedback**: Subtle rounded pill highlight appears only on press or when `CTRL`/`ALT`/`SHIFT`/`FN` is active/locked (bold monospace text).
- **Compact layout**: `37.5dp` row height with `2dp` gaps, balanced 8-key rows including **`≡` (`DRAWER`)** to open the Sessions BottomSheet and **`KEYBOARD`**.
- **Swipe-up popups**: Matching rounded pill bubble with accent border and elevation.

## Modal BottomSheet System (`GhosttySheetStyle`)

- All 4+ sheets (`Bootstrap`, `Settings`, `Sessions`, `More`, `Command Palette`, `Find`) use `Theme.Ghostty.BottomSheetDialog` (transparent window/container, `0dp` elevation) and strip all ancestor backgrounds in `onShow`.
- `GhosttyThemePalette` adapts sheet surface, card, border, text, accent, and light/dark system bar icons dynamically to both dark and light themes.
- Crisp 24dp top corner clipping via `ViewOutlineProvider` and M3 emphasized-decelerate slide + fade entrance animation (`240ms`) on the outer sheet container.
- First-launch `BootstrapBottomSheetDialog` uses TokyoNight `#7AA2F7` primary pill buttons (`#0F141E` text), `#1E222A` / `#2E3440` secondary pills, evenly symmetric margins, and solid rounded pill page indicator dots.

## Command Palette, Profiles & Find

- **Command Palette** (`Ctrl+Alt+O` / More menu): fuzzy search across actions, open sessions, all 8 themes (1-tap live switch), and saved profiles.
- **Profiles** (`~/.config/ghostty/profiles.conf`, `name<TAB>command`): editable in `nano` from the palette and launchable in 1 tap.
- **Find** (`Ctrl+Alt+F` / More menu): case-insensitive grid search with match count, `↑`/`↓` stepping, and 1-tap line copy.

## Branding

- All notification and app shortcut icons use Ghostty's rounded-terminal and Tabler vector icons (`ic_tabler_terminal_2`, `ic_tabler_plus`, `ic_tabler_settings`, updated `ic_service_notification.xml`).
