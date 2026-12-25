# 80sPlayer — Retro Car Cassette Deck

![Vista de muestra de 80sPlayer](docs/80splayer_preview.jpg)

Reproductor de música para **autorradio Android (`minSdk 26` / `targetSdk 30`)** y web con estética clásica de pletina de casete de los años 80: chasis de aluminio cepillado, frontal interior de madera oscura, vúmetros analógicos ámbar en tiempo real y pulsadores mecánicos plateados.

## Características principales

- **Diseño retro de cabina años 80:** Marco exterior de aluminio cepillado con tornillos en las esquinas, frontal de madera oscura, iluminación nocturna ámbar regulable y pantalla de inicio animada con casete giratorio.
- **Vúmetros estéreo analógicos (L/R):** Agujas con balística realista alimentadas por Web Audio API independientemente del nivel de volumen.
- **Ecualizador gráfico de 7 bandas y FX de cinta:** Presets clásicos ochenteros y procesado analógico configurable (`OFF` / `LOW` / `MEDIUM` / `HIGH`) para saturación magnética, ruido de cinta (*hiss*), *wow & flutter*, amplitud estéreo y sonidos mecánicos de casete.
- **Amplia compatibilidad de formatos:** Reproducción de archivos locales **MP3, M4A, AAC, FLAC, WAV, OGG y OPUS** (con decodificador nativo integrado en Android para pistas `.opus` en hardware Rockchip).
- **Explorador interno y USB para autorradio:** Acceso directo a memoria interna y unidades USB, escaneo automático de biblioteca, extracción nativa de carátulas y soporte para abrir pistas directamente desde exploradores externos.
- **Reproducción continua y memoria de sesión:** Servicio en segundo plano, recuperación limpia de audio al suspender/encender el coche (ACC OFF/ON) y guardado automático de la pista y el segundo exacto de reproducción.
- **Se ha reescrito la app en kotlin y se elimina las dependencias de webview.**
## Requisitos de desarrollo

- **Node.js** (18+) para compilar la interfaz web (`React + TypeScript + Vite + Tailwind CSS`).
- **Android Studio** (SDK 34 / Gradle) para generar e instalar el APK en dispositivos Android 8.0+.

## Comandos rápidos (Web y sincronización)

```bash
# Instalar dependencias
npm install

# Ejecutar en modo desarrollo en el navegador
npm run dev

# Verificar tipos TypeScript
npm run lint

# Compilar la web y sincronizarla con Android (android/app/src/main/assets/www/)
npm run android:sync
```

## Compilar el APK en Android Studio

Consulta la guía detallada en [`ANDROID_BUILD.md`](ANDROID_BUILD.md):

1. Si modificaste archivos web, ejecuta primero `npm run android:sync`.
2. Abre la carpeta `android/` en **Android Studio** (**Open** → selecciona `android/`).
3. Espera a que termine **Gradle Sync**.
4. Ve a **Build > Build Bundle(s) / APK(s) > Build APK(s)** para generar `app-debug.apk`.
## Modificar Colores 

Para modificar los colores del marco metálico, efecto madera del fondo y demás, ir al archivo RetroThem.kt dentro de la carpeta ui
