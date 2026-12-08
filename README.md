# MiTube para Samsung TV (Tizen)

Este repositorio es independiente de MiTube móvil, TV Android y PC.

Las Samsung Smart TV usan Tizen y no pueden ejecutar la librería que busca los vídeos
(NewPipeExtractor). Por eso hay dos partes:

1. **Servidor** (carpeta `server`): un programa que corre en tu PC (o en otro equipo de la casa),
   busca los vídeos y se los entrega a la TV.
2. **App de la TV** (carpeta `tizen`): una app pequeña que se conecta al servidor.
   La interfaz (carpeta `web`) la sirve el propio servidor.

## 1. Servidor

1. Sube todo este repositorio a GitHub y espera a que *Actions* termine en verde.
2. Descarga el artefacto `MiTube-Servidor` (trae Java incluido), descomprímelo y abre
   `MiTubeServidor.exe`. Si falla, usa `MiTube-Servidor-Java` (necesita Java 17 instalado)
   y abre `bin\mitube-server.bat`.
3. Windows preguntará por el firewall: permite el acceso en **redes privadas**.
4. En la ventana verás direcciones como `http://192.168.1.50:8787`. Esa es la que va en la TV.
5. Para probar, abre esa dirección en el navegador del PC o del teléfono: debe verse MiTube.

## 2. App de la TV

1. En Tizen Studio crea un proyecto nuevo (TV > Web Application > Basic Project) llamado `MiTube`.
2. Reemplaza `config.xml`, `index.html` e `icon.png` del proyecto por los de la carpeta `tizen`.
3. Compila, firma con tu perfil de certificado y ejecuta en la TV, igual que con tu otra app.
4. La primera vez, escribe la dirección del servidor. Se guarda para las siguientes.

## Mando de la TV

- Flechas: moverse. OK: abrir / pausar.
- En el vídeo: ◄ ► saltan 10 segundos, ▼ pasa al siguiente, Atrás sale.
- Logo de MiTube: vuelve al inicio con las tendencias.
