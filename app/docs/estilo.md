# Estilo visual (§6)

**Tamaño (25/12/2026):** `ui/theme/UiScale.kt` ajusta densidad y letra en `MainActivity.attachBaseContext` (`settings_prefs/ui_scale`, 0 = automático según el ancho frente a 411 dp; `text_scale`). No va en la copia de la nube: es propio de cada pantalla. Los widgets no cambian. Ajustes recuerda la sección al recrearse (`activeCategory` guardable) y «Ver cómo queda en Inicio» abre `Screen.HomePreview`, un Inicio solo para mirar.


> Parte de `app.md` (índice en `/app.md`). Temas, Pixel Retro, icono de la app, formas y Glassmorphism.

---

## 6. Sistema de Estilo Visual (Neo-Glow / Glassmorphism)

- **Temas Soportados:**
  1. *Cyberpunk Rosa (Default):* `#FFFF4081` (Primario Rosa Neón), `#B388FF` (Violeta), fondo ciruela `#14080F` → superficie `#29101F`.
  2. *Azul Petróleo (Petrol):* `#00E5FF` (Cian Neón), fondo `#04141C` → superficie `#0A2B39`.
  3. *Turquesa (Turquoise):* `#00F5D4` (Verde Turquesa Eléctrico), fondo `#031812` → superficie `#093329`.
  - *Cyberpunk Púrpura:* `#D000FF`, fondo `#0F0620` → superficie `#200F3F`. Todas las pantallas (también Ajustes y Buscar) pintan el degradado superficie → fondo, y las ventanas emergentes usan `dialogColor()`/`dialogPanelColor()` (`ui/theme/Surfaces.kt`), nunca un color fijo; en Blanco y Negro siguen oscuras porque su texto es blanco. El PC tiene los mismos fondos (`desktop/.../ui/Theme.kt`).
  4. *Obsidiana AMOLED:* `#FFFFFF` (Blanco Puro), `#000000` (Negro Puro OLED para ahorro de batería).
  5. *Monocromo (Light):* `#000000` (Negro), `#FFFFFF` (Blanco Puro).
  6. *Pixel Retro:* tiene paletas propias, cada una con su clave de `app_theme` (`ui/theme/PixelPalettes.kt`, `isPixelTheme()`/`pixelPalette()`): `pixel` = PICO-8 (`#FF77A8` rosa, `#29ADFF` celeste, `#FFA300` naranja, `#1D2B53` azul oscuro, fondo `#130E26`), `pixel_gameboy` (los 4 verdes de la DMG), `pixel_nes` (rojo, celeste y amarillo de la NES) `pixel_c64` (azul, cian y amarillo verdoso del Commodore 64) y cuatro oscuras de fondo casi negro: `pixel_virtualboy` (rojo sobre negro), `pixel_amber` (monitor de fósforo ámbar), `pixel_phosphor` (CRT verde) y `pixel_dungeon` (Sweetie 16 sobre negro violáceo). Desde la v1.11 además `pixel_synthwave`, `pixel_vaporwave`, `pixel_ocean`, `pixel_lava`, `pixel_sakura`, `pixel_ice` y `pixel_candy` (cada una con su alias de icono y su esquema en el PC). Para añadir otra: `PixelPalettes.kt`, `ALIASES` de `LauncherIcon.kt`, un `activity-alias` en el manifiesto, `THEMES` de `tools/gen_launcher_icons.py` (y ejecutarlo) y `desktop/.../ui/Theme.kt`. En Ajustes › Apariencia cada paleta es un tema más en la cuadrícula (`ThemeGrid`, miniaturas de tres en tres con los colores de `appColorScheme()`), bajo el rótulo «Pixel Retro». Al ser claves de tema normales viajan en la copia y al PC sin cambiar el protocolo. Los accesos rápidos de Inicio usan entonces colores planos de la paleta (`LocalPixelPalette`: primary, secondary, tertiary, onSurfaceVariant) con el icono en `onPrimary`; en el PC, `LocalPixelTheme` (`desktop/.../ui/Theme.kt`) hace lo mismo con las tarjetas de Inicio (`QuickCard`), con el texto en el color de fondo de la paleta y fuente **Pixelify Sans** (Google Fonts, OFL; `res/font/pixelify_sans.ttf`, variable, un `Font` por peso con `FontVariation.weight`). `PixelTypography` (`Type.kt`) pone la fuente en todos los estilos de Material, y como es más ancha, `KevMusicPlayerTheme` reduce el `fontScale` un 10 % en este tema (todos los `sp` de la app, también los `fontSize` escritos a mano). Las esquinas siguen redondeadas: hay ~380 `RoundedCornerShape` literales. El PC tiene el mismo tema (`desktop/.../ui/Theme.kt`, fuente en `resources/font/`).
- **Icono de la app (`data/LauncherIcon.kt`):** "Nota K" (una corchea que forma una K) en los temas normales y "Vinilo K" en pixel art (18 × 18 bloques) en las paletas Pixel Retro. Cada tema tiene un `activity-alias` `.LauncherIcon<Tema>` en el manifiesto con su `@mipmap/ic_launcher_<tema>`; `MainActivity` ya no tiene el filtro `LAUNCHER` y solo el alias de Cyberpunk Rosa viene activado. Con `settings_prefs/launcher_icon_follows_theme` (Ajustes › Apariencia, "Icono a juego con el tema", apagado por defecto) se activa el del tema actual en `MainActivity.onStop()`: cambiarlo con la app en pantalla hace que algunos launchers la cierren. Los iconos (primer plano, fondo y monocromo, y la versión con tuerca de la debug en `src/debug/res`) los genera `tools/gen_launcher_icons.py`: no editarlos a mano; si cambian los colores de un tema, actualizar `THEMES` del script y volver a ejecutarlo.
- **Formas y Redondeados:**
  - Contenedores principales: `RoundedCornerShape(32.dp)` o `28.dp`.
  - Tarjetas e ítems de lista: `RoundedCornerShape(16.dp)` a `20.dp`.
  - Botones y controles de reproducción: `CircleShape` o `RoundedCornerShape(12.dp)`.
- **Efecto de Cristal (Glassmorphism):** Activado dinámicamente mediante `LocalCardTransparencyEnabled`, aplicando capas translúcidas `surfaceVariant.copy(alpha = 0.25f - 0.35f)` sobre fondos dinámicos y degradados oscuros.
- **Contenedores del tema (`withThemedContainers()` en `Theme.kt`):** ningún tema definía `surfaceContainer*` y Material 3 ponía su gris lila en `AlertDialog`, menús y hojas (Cast y Escuchar juntos se veían "grises"). Ahora se derivan de `surface`/`background` con un 5–9 % del primario y un poco de claridad, para todos los temas. Las tarjetas de opción usan `primary` al 8 % con borde al 25 % (`ThemedCard` en `TogetherDialog`), no `OutlinedCard` gris. El stack tecnológico de Acerca de usa `primary` (antes un `#FF0055` fijo).
- **Tasa de Refresco:** Optimizado para pantallas a **120 Hz** con animaciones fluidas y soporte para desactivación manual en dispositivos de gama de entrada.

---
- **Opacidad de la barra inferior (11/12/2026):** con transparencia activa la barra usa `surface` al 97 % (antes 92 %) y la tarjeta del mini-reproductor `surfaceVariant` al 75 % (antes 35 %): la lista se leía a través de ambos. Sigue viéndose tenue bajo la barra.
