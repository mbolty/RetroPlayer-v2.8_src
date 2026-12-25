# Reglas ProGuard / R8 para mantener el renderizador FFmpeg de Media3 cargado por reflexión
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer { *; }
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary { *; }
