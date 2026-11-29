<div align="center">

<img src="docs/assets/icon-512.png" width="96" alt="Ícone do Kafe TV">

# Kafe TV

**Uma tela inicial rápida, limpa e sem anúncios para Google TV / Android TV, LG (webOS) e Samsung (Tizen).**

Design Liquid Glass, receptor **AirPlay** integrado para iPhone e iPad, tema claro/escuro que acompanha o pôr do sol, previsão do tempo ao vivo, envio de fotos do celular por QR Code e destaques dos seus próprios apps de streaming.<br>
Sem anúncios. Sem telemetria. Um clique para voltar à tela inicial original.

![Android TV](https://img.shields.io/badge/Android%20TV%20%2F%20Google%20TV-API%2026%2B-3DDC84?logo=android&logoColor=white)
![webOS](https://img.shields.io/badge/LG-webOS-A50034)
![Tizen](https://img.shields.io/badge/Samsung-Tizen%202.3%2B-1428A0)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

[English](README.md) | **Português (Brasil)**

<br>

<img src=".github/preview.png" width="880" alt="Tela inicial do Kafe TV">

</div>

---

## Novidades no Kafe TV

O Kafe TV começou como um fork do [free-my-tv](https://github.com/simbasjungles/free-my-tv) e traz uma nova identidade (`io.kafetv`, v1.0) junto com grandes recursos e refinamentos visuais:

- **Receptor AirPlay Nativo (iPhone e iPad)** — Espelhe a tela e o áudio do iOS/iPadOS diretamente na sua Android TV sem apps pagos de terceiros. Construído nativamente em Java + C/JNI (`libairplay.so` com `mdnsd`, FairPlay, Ed25519 e Curve25519), com vídeo H.264 `MediaCodec` de baixa latência, áudio AAC-ELD, ajuste automático entre retrato e paisagem, recuperação automática de mDNS ao iniciar ou reconectar o Wi-Fi e opção para ativar/desativar em *Sistema → AirPlay*.
- **Tela de Relógio Liquid Glass e Papel de Parede 4K Integrado** — Relógio Liquid Glass refrativo com AGSL combinado a um papel de parede de montanha em 4K integrado, sem flash cinza ao abrir e com proteção de tela unificada entre Android TV, webOS e Tizen.
- **Gerenciador de Fotos do Celular por QR Code** — Envie e apague suas próprias fotos para a tela inicial e proteção de tela direto do celular pela rede Wi-Fi local escaneando um QR Code na TV (*Proteção de tela → Minhas fotos*), sem precisar de computador nem ADB.
- **Ajustes Reorganizados no Estilo Apple tvOS** — Categorias limpas e objetivas (*Tela inicial, Ajustes da tela inicial, Destaques, Proteção de tela, Clima, Sistema, Configurações da TV*) com visual claro/escuro sólido inspirado no tvOS.
- **Menu de Contexto ao Segurar OK** — Segure **OK** em qualquer app da prateleira ou de *Todos os apps* para reordenar, fixar/desafixar, inspecionar ou desinstalar; apps fixados na prateleira continuam acessíveis em *Todos os apps*.
- **Botões Rápidos Personalizáveis no Topo Direito** — Escolha e reordene os atalhos rápidos no canto superior direito (*TV ao vivo* e *Entradas HDMI*, ao lado dos botões fixos de *Notificações* e *Ajustes*).
- **Cache Atômico do TMDB em Segundo Plano e Suporte ao Nuvio** — Recomendações pré-carregadas em disco e RAM para os cards nunca aparecerem em branco ao ligar a TV, além de links diretos para o **Nuvio** e destaques do seu servidor **Plex**.
- **Busca Integrada no TMDB** — Pesquise filmes e séries diretamente pela tela inicial com histórico de buscas, resolução assíncrona de provedores de streaming e cards detalhados de resultados.
- **Mapeamento de Botões do Controle Dcolor GD1 4K** — Remapeamento dedicado para os botões do controle Dcolor GD1 4K, além de dispositivos TCL, Sony, Hisense, Xiaomi, Vestel, KTC e Formovie.

---

## Recursos Principais

- **Zero Anúncios e Zero Poluição Visual** — Sem fileiras patrocinadas, banners promocionais ou trailers reproduzindo sozinhos.
- **Prateleira de Apps Liquid Glass** — Ícones nítidos com as cores das marcas (Netflix, YouTube, SmartTube, Globoplay, Prime Video, Disney+, HBO Max, Crunchyroll, Nuvio, LocalSend, Apple TV, Spotify, Plex, Stremio, Kodi, VLC e muito mais).
- **Destaques em Alta e Continuar Assistindo** — Escolha entre *Destaques* (filtrados para os apps de streaming instalados na sua TV), a fileira *Continuar assistindo* da Android TV ou o minimalista *Relógio Liquid Glass* no topo da tela inicial.
- **Clima e Gaveta Inferior** — Pressione para baixo a partir da prateleira para abrir as entradas da TV, atalhos rápidos e o card completo de clima (condições atuais, máxima/mínima do dia, previsão de 6 horas ou 5 dias e nascer/pôr do sol via Open-Meteo).
- **Tocando Agora** — Mostra músicas, podcasts ou rádios em reprodução na barra superior e na proteção de tela.
- **Tema Claro e Escuro Guiado pelo Pôr do Sol** — Alterna automaticamente entre modo claro e escuro de acordo com os horários reais de nascer e pôr do sol da sua cidade.
- **Proteção de Tela Integrada** — Apresentação de slides em tela cheia com efeito Ken Burns usando artes em alta ou suas próprias fotos enviadas, com um relógio Liquid Glass no topo.
- **Temporizador de Sono** — Desliga a TV automaticamente entre 5 minutos e 4 horas, com contador flutuante opcional sobre qualquer app.
- **Seguro e Reversível** — Não precisa de root. Nenhum pacote do sistema é desinstalado (apenas desativado por usuário via ADB local). Um clique em *Original* restaura tudo, e um watchdog integrado reverte automaticamente caso ocorram falhas repetidas.

---

## Instalação

### Google TV / Android TV

#### Pré-requisitos
- **Na TV:** Ative as *Opções do desenvolvedor* (*Configurações → Sistema → Sobre → Versão do SO da Android TV* 7 vezes) e ative a **Depuração USB** (ou **Depuração sem fio**).
- **No computador:** JDK 17+, Android SDK (`build-tools;34.0.0`, `platforms;android-34` e `ndk` para compilar `libairplay.so`), `adb` e Bash (Git Bash ou WSL no Windows).

#### 1. Configurar (`config.properties`)
Ao executar `./build.sh` pela primeira vez, o arquivo `config.properties` (ignorado pelo git) é criado a partir de `config.example.properties`. Todas as opções são opcionais e também podem ser ajustadas diretamente na TV:

| Chave | Descrição | Padrão |
|---|---|---|
| `tmdb_key` | [Chave gratuita da API do TMDB](https://www.themoviedb.org/settings/api) para os destaques em alta (também pode ser enviada pelo celular via QR Code na TV) | vazio |
| `tmdb_region` | Código de duas letras do país do catálogo de streaming (`BR`, `PT`, `US`, `DE`, …) | `US` |
| `watchmode_key` | [Chave opcional da API Watchmode](https://api.watchmode.com/) para abrir os destaques diretamente na página do título | vazio |
| `plex_url`, `plex_token` | URL `plex.direct` e token opcionais para incluir os lançamentos do seu servidor Plex | vazio |
| `latitude`, `longitude`, `city` | Coordenadas iniciais e nome da cidade para o clima (editável na TV em *Clima → Cidade*) | — |
| `language` | `auto` (segue o idioma da TV) ou código do idioma (`pt`, `en`, `es`, `de`, …) | `auto` |
| `temperature` | `C`, `F` ou `auto` | `auto` |
| `theme` | `auto` (escuro do pôr ao nascer do sol), `light` ou `dark` | `auto` |
| `screensaver` | `true` para usar a proteção de tela do Kafe TV; `false` para manter a original da TV | `true` |

#### 2. Compilar e Instalar
```bash
./build.sh
adb connect <IP_DA_TV>:<PORTA>
adb install -r KafeTV.apk
```

> **Dica:** Para gerar um APK genérico sem `config.properties` (detectando cidade e região automaticamente pelo fuso horário da TV), execute `./build.sh --generic`.

#### 3. Ativar na TV
Abra **Kafe TV → Tela inicial → Kafe TV** e aceite o aviso *Permitir depuração USB?* marcando *Sempre permitir*.

Para voltar à tela inicial de fábrica a qualquer momento: **Kafe TV → Tela inicial → Original**.

---

### LG (webOS) e Samsung (Tizen)

O Kafe TV inclui uma versão web leve em ES5 (`web/`) empacotada para TVs LG webOS e Samsung Tizen:

```bash
# LG webOS (Modo Desenvolvedor)
python3 webos/build.py
python3 webos/install.py <IP_DA_TV>

# Samsung Tizen (Modo Desenvolvedor, assinado com seu perfil de certificado Tizen/Samsung)
python3 tizen/build.py --sign <PERFIL>
python3 tizen/install.py <IP_DA_TV>
```

---

## Enviando Suas Próprias Fotos

Você pode adicionar até 100 fotos personalizadas para a tela inicial e proteção de tela de duas formas:

1. **Pelo celular (QR Code):** Na TV, abra **Kafe TV → Proteção de tela → Minhas fotos**, escaneie o QR Code com o celular na mesma rede Wi-Fi e envie ou apague fotos direto pelo navegador.
2. **Pelo computador (ADB):**
   ```bash
   python3 tools/photos.py <IP_DA_TV> foto1.jpg ferias/
   ```

As fotos são recortadas automaticamente em 16:9 a 1080p com os metadados EXIF/GPS removidos.

---

## Arquitetura

O aplicativo Android é compilado **sem Gradle e com zero dependências Java de terceiros** (`aapt2 → clang (NDK) → javac → d8 → zipalign → apksigner`), gerando um APK enxuto de ~3 MB desenhado diretamente em um único `Canvas` a 60 fps com shaders AGSL.

| Arquivo / Diretório | Finalidade |
|---|---|
| [`HomeView.java`](app/src/io/kafetv/HomeView.java), [`HomeDrawer.java`](app/src/io/kafetv/HomeDrawer.java), [`AllAppsSheet.java`](app/src/io/kafetv/AllAppsSheet.java), [`ContextMenuPanel.java`](app/src/io/kafetv/ContextMenuPanel.java), [`NotificationPanel.java`](app/src/io/kafetv/NotificationPanel.java) | Renderização da tela inicial, gaveta inferior, grade de Todos os apps, menu de contexto ao segurar OK e Central de Notificações |
| [`HomeApps.java`](app/src/io/kafetv/HomeApps.java) | Descoberta de apps, gerenciamento da prateleira, botões superiores personalizáveis, entradas da TV e detecção de streaming sticks |
| [`HomeMode.java`](app/src/io/kafetv/HomeMode.java) | Alternância entre Kafe TV e Original via ADB local (`127.0.0.1:5555`), limpeza segura de bloatware e proteção de pacotes `PROTECTED` |
| [`AirPlayServer.java`](app/src/io/kafetv/AirPlayServer.java), [`AirPlayActivity.java`](app/src/io/kafetv/AirPlayActivity.java), [`AirPlayCrypto.java`](app/src/io/kafetv/AirPlayCrypto.java), [`BinaryPlist.java`](app/src/io/kafetv/BinaryPlist.java) | Receptor AirPlay nativo (RTSP, espelhamento H.264 `MediaCodec` de baixa latência, áudio AAC-ELD, Binary Plist) |
| [`app/jni/`](app/jni) | Biblioteca nativa `libairplay.so` (C/JNI: anunciador `mdnsd` IPv4/IPv6, FairPlay `playfair`, `Ed25519`, `Curve25519`) |
| [`RemoteKeys.java`](app/src/io/kafetv/RemoteKeys.java), [`RemoteKeyService.java`](app/src/io/kafetv/RemoteKeyService.java) | Remapeamento dedicado de botões do controle remoto (Dcolor GD1 4K, TCL, Sony, Hisense, Xiaomi, Vestel, KTC, Formovie) |
| [`Recs.java`](app/src/io/kafetv/Recs.java), [`PlexClient.java`](app/src/io/kafetv/PlexClient.java), [`WatchmodeClient.java`](app/src/io/kafetv/WatchmodeClient.java), [`WatchEnricher.java`](app/src/io/kafetv/WatchEnricher.java) | Destaques em alta do TMDB com cache atômico em segundo plano, links diretos Nuvio/Watchmode, enriquecimento do Continuar Assistindo e integração com Plex |
| [`TmdbSearchDialog.java`](app/src/io/kafetv/TmdbSearchDialog.java) | Diálogo modal de busca no TMDB com histórico, resolução assíncrona de provedores de streaming e cards detalhados |
| [`HomeData.java`](app/src/io/kafetv/HomeData.java) | Previsão do tempo, horários de nascer/pôr do sol e geocodificação de cidades (Open-Meteo) |
| [`DreamView.java`](app/src/io/kafetv/DreamView.java), [`GlassClock.java`](app/src/io/kafetv/GlassClock.java) | Proteção de tela Ken Burns e relógio Liquid Glass em AGSL |
| [`SettingsActivity.java`](app/src/io/kafetv/SettingsActivity.java), [`QrPairingScreen.java`](app/src/io/kafetv/QrPairingScreen.java) | Interface de ajustes inspirada no Apple tvOS para tela inicial, AirPlay, prateleira, botões superiores, teclas do controle, clima, Minhas fotos e chave TMDB |
| [`LanServer.java`](app/src/io/kafetv/LanServer.java), [`PhotoPage.java`](app/src/io/kafetv/PhotoPage.java), [`KeyPage.java`](app/src/io/kafetv/KeyPage.java), [`Qr.java`](app/src/io/kafetv/Qr.java) | Servidores HTTP locais temporários e gerador de QR Code para envio de fotos pelo celular e cadastro da chave TMDB |
| [`WatchNext.java`](app/src/io/kafetv/WatchNext.java), [`WatchArt.java`](app/src/io/kafetv/WatchArt.java) | Leitor do canal *Continuar assistindo* da Android TV e carregador local de artes |
| [`SleepTimer.java`](app/src/io/kafetv/SleepTimer.java), [`SleepOverlay.java`](app/src/io/kafetv/SleepOverlay.java) | Agendamento do temporizador de sono e contador flutuante sobreposto |
| [`Watchdog.java`](app/src/io/kafetv/Watchdog.java) | Rede de segurança que restaura automaticamente o launcher de fábrica após 3 falhas em 5 minutos |
| [`web/`](web), [`webos/`](webos), [`tizen/`](tizen) | Tela inicial web em ES5 e empacotadores para LG webOS e Samsung Tizen |
| [`tools/`](tools) | Validação de build (`check.sh`), gerador de artes (`make_art.py`), validador de traduções (`translate.py`) e enviador de fotos (`photos.py`) |

---

## Privacidade

Sem contas, sem analytics, sem telemetria e sem rastreadores. O Kafe TV se comunica exclusivamente com:

- **TMDB** (`api.tmdb.org` / `image.tmdb.org`) — destaques em alta, buscas e artes (somente quando uma chave TMDB está configurada).
- **Open-Meteo** (`api.open-meteo.com` / `geocoding-api.open-meteo.com`) — previsão do tempo e horários de nascer/pôr do sol para a cidade escolhida.
- **Watchmode** / **Plex** — apenas se você configurar explicitamente suas chaves/URL em `config.properties`.
- **Rede Wi-Fi Local** — anúncios mDNS para o receptor AirPlay (quando ativado) e servidores HTTP locais temporários enquanto as telas de QR Code (*Minhas fotos* / *Chave TMDB*) estiverem abertas.

---

## Créditos e Agradecimentos

- **Projeto Original:** O Kafe TV é um fork construído sobre o **[Free My TV](https://github.com/simbasjungles/free-my-tv)** por [`simbasjungles`](https://github.com/simbasjungles) e seus colaboradores. Muito obrigado a eles por criarem a base original dessa tela inicial rápida e sem anúncios para TV.
- **Tipografia e Ícones:** Fonte [Inter](https://rsms.me/inter/) (OFL) e [Material Symbols](https://fonts.google.com/icons) (Apache 2.0).
- **Gerador de QR Code:** Baseado na [biblioteca geradora de QR Code do Project Nayuki](https://www.nayuki.io/page/qr-code-generator-library) (MIT).

---

## Licença

Distribuído sob a [Licença MIT](LICENSE).
