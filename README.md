<div align="center">

<img src="docs/assets/icon-512.png" width="96" alt="">

# Free My TV

**Uma tela inicial rápida, limpa e sem anúncios para Google TV / Android TV, LG (webOS) e Samsung (Tizen).**

Recomendações em alta dos seus próprios apps de streaming, receptor **AirPlay** nativo para espelhar iPhone/iPad, previsão do tempo num piscar de olhos, cabeçalho com relógio e clima, e visual que acompanha o pôr do sol.<br>
Sem anúncios. Sem telemetria. Um botão para voltar ao original.

<img src=".github/preview.webp" width="880" alt="Tela inicial do Free My TV">

</div>

---

## O que o app oferece

- **Zero anúncios.** Sem fileiras patrocinadas, banners ou trailers automáticos.
- **Receptor AirPlay nativo (iPhone / iPad).** Espelhe a tela e o áudio do seu iPhone ou iPad diretamente na Android TV sem precisar de aplicativos pagos ou de terceiros. A TV aparece automaticamente na Central de Controle do iOS com o próprio nome configurado no sistema Android, ajusta a proporção em retrato ou paisagem e pode ser ativada/desativada em *Configurações da Tela Inicial → AirPlay*.
- **Seus apps em destaque na prateleira Liquid Glass.** Ícones estilizados com as cores de cada marca (Netflix, YouTube, SmartTube, Globoplay, Prime Video, Disney+, Max, Crunchyroll, Nuvio, LocalSend, Apple TV, Spotify, Plex, Stremio, Kodi, VLC e mais). Segure **OK** em qualquer app para reordenar direto na tela inicial.
- **Em alta nos seus apps ("Para você").** De 3 a 6 recomendações renovadas a cada hora a partir do catálogo do TMDB, filtradas apenas pelos serviços de streaming instalados na sua TV (com suporte a deep links diretos no **Nuvio** ou biblioteca pessoal do **Plex**). Atualização atômica em segundo plano com pré-carregamento em disco e RAM para que os cards nunca fiquem vazios ao ligar a TV. O cabeçalho exibe a saudação ao lado do **relógio e do clima atual** (ícone + temperatura).
- **Continuar Assistindo** (*Google TV e Android TV*). Em *Configurações da Tela Inicial → Topo da tela*, escolha entre **Sugestões**, **Continuar assistindo** (retoma filmes e séries de onde parou) ou **Relógio**.
- **Botões do Topo personalizáveis.** Escolha e ordene até 3 atalhos rápidos no canto superior direito: **TV ao vivo**, **Entradas HDMI** (desativado automaticamente em TV Sticks sem entradas HDMI), **Todos os apps** e **Configurações da TV**.
- **Remapeamento de botões do controle remoto.** Configure o que cada botão dedicado do controle abre (*Netflix, YouTube, Prime Video, Disney+* no **Dcolor GD1 4K**, além de controles TCL, Sony, Hisense, Xiaomi, Vestel e KTC).
- **Gaveta inferior com Clima e Atalhos.** Pressione para baixo na prateleira para abrir as entradas da TV, atalhos rápidos e o card completo de **Clima** (temperatura atual, condição, máxima/mínima, previsão das próximas 6 horas ou 5 dias, nascer e pôr do sol via Open-Meteo).
- **Tocando agora.** Exibe música, podcast ou rádio em reprodução em segundo plano na barra superior e no protetor de tela.
- **Claro de dia, escuro à noite.** Acompanha automaticamente o horário real do pôr do sol da sua cidade.
- **Protetor de tela integrado.** Fotos em tela cheia das recomendações (ou das **Suas Fotos** enviadas pelo computador) com efeito Ken Burns e relógio Liquid Glass.
- **Desligar automático (Sleep Timer).** Desliga a TV após 5 minutos a 4 horas, com contador opcional sobre qualquer app.
- **Seguro e reversível.** Sem necessidade de root. Nenhum pacote do sistema é desinstalado — um clique em *Original* restaura o launcher de fábrica, e o watchdog reverte sozinho caso ocorram falhas.

---

## Compilação e Instalação (Google TV / Android TV)

### Pré-requisitos
- **Na TV:** ative as *Opções do desenvolvedor* (*Configurações → Sistema → Sobre → Versão do SO da Android TV* 7 vezes) e ligue a **Depuração USB** (ou Depuração por Wi-Fi).
- **No computador:** JDK 17+, Android SDK (`build-tools;34.0.0`, `platforms;android-34` e `ndk` para compilar o módulo nativo `libairplay.so`), `adb` e Git Bash (no Windows).

### 1. Configurar (`config.properties`)
Na primeira execução, o `./build.sh` cria o arquivo `config.properties` (ignorado pelo Git). Principais opções:

| Chave | Descrição | Padrão |
|---|---|---|
| `tmdb_key` | Chave gratuita da API do [TMDB](https://www.themoviedb.org/settings/api) (também pode ser enviada pelo celular via QR Code na TV) | vazio |
| `tmdb_region` | País de catálogo dos streamings (`BR`, `US`, `PT`…) | `BR` |
| `watchmode_key` | Chave opcional do [Watchmode](https://api.watchmode.com/) para abrir diretamente a página do título no app | vazio |
| `plex_url`, `plex_token` | Endereço `plex.direct` e token opcionais do seu servidor Plex | vazio |
| `latitude`, `longitude`, `city` | Coordenadas e nome da cidade inicial do clima (editável na TV em *Cidade*) | — |
| `language` | `auto` (segue o idioma da TV) ou código (`pt`, `en`, `es`…) | `auto` |
| `temperature` | `C`, `F` ou `auto` | `auto` |
| `theme` | `auto` (escuro do pôr ao nascer do sol), `light` ou `dark` | `auto` |
| `screensaver` | `true` usa o protetor de tela do Free My TV; `false` mantém o original da TV | `true` |

### 2. Compilar e instalar via ADB
```bash
./build.sh
adb connect <IP_DA_TV>:<PORTA>
adb install -r FreeMyTV.apk
```

### 3. Ativar na TV
Abra o app **Free My TV** → **Tela Inicial** → **Free My TV** e aceite o alerta *Permitir depuração USB?* marcando *Sempre permitir*.

Para voltar ao launcher original a qualquer momento: **Free My TV** → **Tela Inicial** → **Original**.

---

## Suas próprias fotos no Protetor de Tela (opcional)

Com a TV conectada via ADB, envie fotos ou pastas inteiras do computador:

```bash
python3 tools/photos.py <IP_DA_TV> foto1.jpg ferias/
```

As imagens são convertidas para 16:9 em 1080p, sem metadados de localização (EXIF), e gerenciadas em *Configurações da Tela Inicial → Minhas fotos* (até 100 fotos).

---

## Arquitetura do Projeto

O aplicativo Android é construído **sem Gradle e sem dependências Java externas** (`aapt2 → clang (NDK) → javac → d8 → zipalign → apksigner`), gerando um APK enxuto de ~1.9 MB desenhado diretamente em `Canvas` a 60 fps com shaders AGSL (Liquid Glass).

| Arquivo / Pasta | Função |
|---|---|
| [`HomeView.java`](app/src/io/freemytv/HomeView.java) | Tela inicial (cabeçalho com relógio/clima, cards, prateleira Liquid Glass, gaveta inferior e grade Todos os Apps) |
| [`HomeApps.java`](app/src/io/freemytv/HomeApps.java) | Descoberta de apps, prateleira, botões do topo, entradas de TV e proteção em TV Sticks |
| [`HomeMode.java`](app/src/io/freemytv/HomeMode.java) | Alternância entre modo Free My TV e Original via ADB local (`127.0.0.1:5555`), debloat seguro e lista `PROTECTED` |
| [`AirPlayServer.java`](app/src/io/freemytv/AirPlayServer.java), [`AirPlayActivity.java`](app/src/io/freemytv/AirPlayActivity.java), [`AirPlayCrypto.java`](app/src/io/freemytv/AirPlayCrypto.java) | Receptor AirPlay nativo (RTSP, espelhamento de vídeo H.264 de baixa latência via `MediaCodec`, áudio AAC-ELD e Binary Plist) |
| [`app/jni/`](app/jni) | Biblioteca nativa `libairplay.so` (C/JNI: anúncio `mdnsd` em IPv4/IPv6, FairPlay `playfair`, `Ed25519` e `Curve25519`) |
| [`RemoteKeys.java`](app/src/io/freemytv/RemoteKeys.java) | Interceptação e remapeamento dos botões dedicados do controle remoto (Dcolor GD1 4K, TCL, Sony, Hisense, Xiaomi, etc.) |
| [`Recs.java`](app/src/io/freemytv/Recs.java) | Recomendações do TMDB com staging atômico em segundo plano, integração Nuvio/Watchmode e Plex |
| [`HomeData.java`](app/src/io/freemytv/HomeData.java) | Previsão do tempo, nascer/pôr do sol e busca de cidades (Open-Meteo) |
| [`DreamView.java`](app/src/io/freemytv/DreamView.java) | Protetor de tela com efeito Ken Burns e relógio Liquid Glass |
| [`SettingsActivity.java`](app/src/io/freemytv/SettingsActivity.java) | Interface de configurações da tela inicial, AirPlay, prateleira, botões do topo, controle remoto e chave TMDB |
| [`KeyPage.java`](app/src/io/freemytv/KeyPage.java), [`Qr.java`](app/src/io/freemytv/Qr.java) | Servidor HTTP local temporário e gerador de QR Code para envio da chave TMDB pelo celular |
| [`WatchNext.java`](app/src/io/freemytv/WatchNext.java), [`WatchArt.java`](app/src/io/freemytv/WatchArt.java) | Leitura e artes locais da fila *Continuar Assistindo* do Android TV |
| [`SleepTimer.java`](app/src/io/freemytv/SleepTimer.java), [`SleepOverlay.java`](app/src/io/freemytv/SleepOverlay.java) | Temporizador de desligamento automático e pílula flutuante |
| [`Watchdog.java`](app/src/io/freemytv/Watchdog.java) | Processo de segurança que restaura o launcher original em caso de falhas repetidas |
| [`web/`](web), [`webos/`](webos), [`tizen/`](tizen) | Versão web e empacotadores para TVs LG (webOS) e Samsung (Tizen) |
| [`tools/translate.py`](tools/translate.py) | Validador e gerenciador dos catálogos de tradução (`app/assets/i18n/*.json`) |

---

## Privacidade

Sem contas, sem telemetria e sem rastreadores. O aplicativo se comunica exclusivamente com:
- **TMDB** (`api.themoviedb.org` / `image.tmdb.org`) para buscar os títulos em alta e pôsteres quando uma chave TMDB está configurada;
- **Open-Meteo** (`api.open-meteo.com` / `geocoding-api.open-meteo.com`) para o clima e horários do sol da cidade escolhida;
- **Watchmode** e **Plex** apenas se você configurar suas respectivas chaves no `config.properties`;
- **Rede local (Wi-Fi)** para anunciar o receptor AirPlay ao seu iPhone/iPad quando a opção *AirPlay* estiver ligada.

---

## Licença

[MIT](LICENSE).
