# GeoRu (GeoFamily)

Ubicación familiar en tiempo real.

- **Panel (web):** `index.html`, publicado en GitHub Pages. Mapa mundial, lista de miembros, rastro de 1 h / 6 h / 24 h / 7 días, editar nombre y color, eliminar.
- **App Android:** `android/` (Kotlin). Pide permisos de ubicación (incluido "todo el tiempo"), notificaciones y batería; envía la posición cada minuto con un servicio en primer plano y una notificación visible permanente. Se reactiva al reiniciar el móvil.
- **APK:** GitHub Actions la compila en cada cambio de `android/` y la publica en *Releases* → `releases/latest/download/GeoRu.apk`.
- **Datos:** Firebase Realtime Database, ruta `families/<código>/…`. Reglas en `database.rules.json`: solo quien conoce el código de familia puede leer o escribir.
