# Traductor en vivo

App Android que traduce una conversación entre dos personas, **sin conexión**: una habla al móvil y la otra lleva
auriculares Bluetooth LE Audio.

| Lado | Escucha por | Reconoce | Traduce al | Suena por |
|---|---|---|---|---|
| **Móvil** (arriba) | micro del móvil | idioma de arriba | idioma de abajo | auriculares |
| **Auriculares** (abajo) | micro de los auriculares | idioma de abajo | idioma de arriba | altavoz del móvil |

Idiomas: de serie inglés y español; con **Añadir idiomas** se eligen otros entre los que reconoce el móvil sin
conexión y traduce ML Kit.

## Uso

1. La primera vez, **con conexión**, pulsa **Preparar idiomas**: baja los modelos de traducción (~30 MB por idioma) y
   pide al sistema el paquete de reconocimiento de voz de cada idioma. También dice si hay voz sintética sin conexión;
   si no la hay, se instala en Ajustes > Sistema > Idiomas > Salida de texto a voz (sin ella el idioma sirve igual con el
   sonido silenciado). Cuando los dos idiomas elegidos quedan listos, el botón deja su sitio a **Añadir idiomas**; vuelve
   si se elige un idioma sin preparar o si falla una traducción.
2. Conecta los auriculares LE Audio.
3. Cada apartado (Móvil y Auriculares) tiene su selector de idioma y su botón, que dice el idioma que escucha. Toca
   **Habla el móvil (…)** o **Hablan los auriculares (…)**. El turno se mantiene frase tras frase hasta tocar el otro botón o
   **Parar**. La escucha no se corta nunca durante el turno, ni mientras suena la traducción: un discurso seguido se
   traduce entero, con algo de retraso (si el retraso pasa de 2 s, la línea de estado lo dice). Si las traducciones se
   acumulan, la voz acelera hasta 1,8 veces. Sin auriculares, el cancelador de eco del sistema evita que el micro
   recoja la voz traducida (solo si el móvil no lo tiene, el micro se silencia mientras suena).

**Añadir idiomas** enseña todos los idiomas posibles (✓ = reconocimiento ya instalado); los que se marcan salen en los
dos selectores y los nuevos se preparan solos.

**Silenciar** quita la voz: la traducción solo sale escrita, en letra grande, en lugar del registro. **Activar sonido**
lo devuelve.

Sin auriculares LE Audio funciona en modo prueba, solo con el micro y el altavoz del móvil.

El registro de la pantalla muestra por qué micrófono se escucha y por qué salida suena cada frase. Si la app se cierra
por un fallo, al volver a abrirla el registro enseña la traza.

## Cómo funciona

- `Listener.kt`: reconocedor de voz **en el dispositivo** (`SpeechRecognizer.createOnDeviceSpeechRecognizer`) o, si el
  sistema no lo ofrece, el reconocedor por defecto con `EXTRA_PREFER_OFFLINE` (sin conexión si el idioma está
  descargado); el registro dice cuál usa. Trabaja en una sesión segmentada; el audio no lo coge él, se lo pasa
  `MicStream.kt` por `EXTRA_AUDIO_SOURCE` desde el micrófono elegido. Si la sesión se cierra (silencio, error
  recuperable), se vuelve a abrir sola; tras 5 errores seguidos se para.
- `MicStream.kt`: el micro graba sin parar todo el turno; un hilo encola el audio y otro lo entrega a la sesión actual
  del reconocedor. Lo que se dice mientras una sesión se cierra y se abre la siguiente espera en la cola (hasta 60 s) y
  se reconoce después: se retrasa, pero no se pierde.
- `Translators.kt`: traducción con Google ML Kit (modelos locales).
- `Speaker.kt`: TextToSpeech sintetiza a un fichero y un `MediaPlayer` lo reproduce en el dispositivo elegido (TTS no
  deja elegir la salida). Usa una voz que no necesite red.
- `AudioRoutes.kt`: localiza micro y altavoz del móvil y los auriculares LE Audio (`TYPE_BLE_HEADSET`). Para abrir el
  micro de los auriculares pone el modo comunicación con ellos como dispositivo de comunicación.
- `Lang.kt`: idiomas (etiqueta BCP-47 con región y código de ML Kit) y el catálogo: los idiomas que el reconocedor
  admite en el dispositivo y ML Kit traduce. Si el reconocedor no sabe decirlo, una lista fija de idiomas comunes.

Requisitos: Android 15 o superior, 64 bits (arm64), un reconocedor de voz en el dispositivo (en Pixel, el de Google) y
auriculares Bluetooth LE Audio.

## Compilar

Herramientas portables en `D:\Android` (JDK 17, Android SDK 36). Gradle 8.14.3 lo baja el wrapper.

```powershell
$env:JAVA_HOME='D:\Android\jdk-17'; $env:ANDROID_HOME='D:\Android\Sdk'
.\gradlew.bat assembleDebug
# APK: app\build\outputs\apk\debug\app-debug.apk
```

Instalar en el móvil (depuración USB activada):

```powershell
D:\Android\Sdk\platform-tools\adb.exe install -r app\build\outputs\apk\debug\app-debug.apk
```

## APK y clave de firma

- `dist/`: las APK ya compiladas, listas para `adb install -r`.
- `signing/debug.keystore`: el keystore de depuración estándar de Android (alias `androiddebugkey`, contraseñas
  `android`), el mismo que en tdt-tv. No es un secreto ni es apto para publicar en una tienda; sirve para que cualquier
  máquina firme igual y la APK se instale encima de la anterior.
