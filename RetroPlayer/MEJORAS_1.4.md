# RetroPlayer 1.4 — cambios técnicos

## Requisitos
- Android mínimo: 8.0 Oreo (API 26).
- Compile SDK: 34 (conservado dentro de la compatibilidad del Android Gradle Plugin incluido).
- Target SDK: 34.
- Java: 17.

## Cambios
- Permisos de biblioteca: solo READ_MEDIA_AUDIO (Android 13+) o READ_EXTERNAL_STORAGE (Android 8–12) habilitan el escaneo general. Los permisos de notificaciones y micrófono ya no se interpretan como acceso a música.
- SAF: se conserva únicamente el permiso persistente de lectura, suficiente para explorar y reproducir audio.
- USB: filtros separados para eventos USB y eventos de montaje de volumen; refresco con debounce y liberación de callbacks al detener el detector.
- Espectro: colores precalculados, sin generación aleatoria ni invalidación continua cuando está pausado o inactivo.
- Gradle: minSdk 26, compileSdk 34, versión 1.4 / code 5.

## Validación pendiente
Este paquete es una actualización de fuentes. No se ha podido ejecutar Gradle/Android SDK en este entorno. Antes de distribuir, compilar Debug y Release y probar en Android 8, 12, 13, 14 y una versión actual; además probar USB OTG, SAF, permisos denegados y reproducción en segundo plano.
