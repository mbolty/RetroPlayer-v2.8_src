# Compilar APK en Android Studio (Android 8.0 Oreo API 26+)

La carpeta `android/` contiene el proyecto nativo completo listo para abrir en Android Studio, con:
- **Compatibilidad:** `minSdk 26` (Android 8.0+) y `targetSdk 30` (Android 11 / API 30).
- **Pantalla completa inmersiva:** oculta la barra superior de estado y la barra de navegación automáticamente.
- **Reproducción en segundo plano:** incluye `AudioPlaybackService` (Foreground Service + WakeLock) para que la música no se detenga al cambiar de app o apagar la pantalla.
- **Selector nativo y escáner USB/memoria:** conectado a los botones **AÑADIR MÚSICA** y **ESCANEAR USB / MEMORIA** para reproducir archivos MP3, M4A, OPUS, FLAC o WAV en streaming local directo (sin límite de memoria en autorradios).
- **Bundle offline incluido:** la web compilada ya está copiada en `android/app/src/main/assets/www/`.

## Pasos para generar el APK

1. Descarga o abre este proyecto y, desde **Android Studio**, selecciona **Open** y elige la carpeta `android/`.
2. Espera a que finalice la sincronización de Gradle (**Gradle Sync**).
3. En el menú superior pulsa **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
4. Cuando termine, pulsa **locate** en la notificación para obtener el archivo `app-debug.apk` (en `android/app/build/outputs/apk/debug/`).

## Si modificas la interfaz web

Ejecuta en la raíz del proyecto:

```bash
npm run android:sync
```

Esto vuelve a compilar la app web en `dist/` y actualiza automáticamente `android/app/src/main/assets/www/`.
