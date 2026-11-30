# RawGrade

*[Read in English](README.md)*

Edición de color en tiempo real para fotos RAW en Android.

- Abre DNG (incluidos los DNG 1.7 comprimidos con JPEG XL de los teléfonos recientes) y otros formatos compatibles con LibRaw, como el ARW de Sony.
- Ajustes en la GPU (GLES) con vista previa en vivo: exposición, contraste, altas luces, sombras, temperatura, matiz, saturación e intensidad, además de un histograma.
- Zoom con dos dedos (pellizcar) y desplazamiento con dos dedos, doble toque para 3×/ajustar, y mantener presionado para comparar antes/después.
- Toca el valor de un control deslizante para escribir un número exacto.
- Ajustes preestablecidos con nombre.

Tecnologías: Kotlin + Jetpack Compose, LibRaw 0.22.3 (incluido en el repositorio, con un pequeño decodificador de mosaicos JPEG XL en `decoders/dng.cpp`) mediante el NDK, y libjxl v0.11.1 (estática).

## Descarga

Descarga el APK desde [Releases](https://github.com/Kuzekunn/rawgrade/releases). Requiere Android 10 o superior (arm64). Debes permitir la instalación de aplicaciones de origen desconocido.

## Compilación

Requisitos: Android SDK con el NDK `27.2.12479018` y CMake `3.22.1`, JDK 17, Ninja (incluido con el CMake del SDK) y git.

```sh
# 1. Compilar libjxl estática para el equipo y las ABI de Android (clona libjxl la primera vez)
ANDROID_SDK_ROOT=/ruta/a/Android/Sdk third_party/build_jxl.sh

# 2. Compilar la app
echo "sdk.dir=/ruta/a/Android/Sdk" > local.properties
./gradlew assembleRelease
```

El APK queda en `app/build/outputs/apk/release/`. ABI compatibles: `arm64-v8a` y `x86_64`. Las compilaciones release se firman con la clave de depuración estándar de Android; usa tu propia configuración de firma para distribuirla.

`app/src/main/cpp/hosttest/` contiene un pequeño programa de escritorio que ejecuta el código de decodificación y ajuste sobre los archivos RAW indicados en la línea de comandos.

## Licencia

RawGrade se distribuye bajo la licencia MIT (ver [LICENSE](LICENSE)). LibRaw se usa bajo LGPL 2.1 / CDDL 1.0 (ver `app/src/main/cpp/libraw/`). libjxl es BSD-3-Clause.
