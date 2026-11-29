# Plano de Ação: Remoção do Suporte a TVs LG (webOS) e Samsung (Tizen)

> **Objetivo:** Limpar completamente o suporte às plataformas LG (webOS) e Samsung (Tizen) do repositório **Kafe TV**, mantendo o projeto 100% focado em builds **Android TV / Google TV** (`KafeTV.apk`), com pipeline de validação, traduções, configurações e documentação consistentes.
>
> **Decisão sobre `docs/`:** A pasta `docs/` (site estático publicado via GitHub Pages em `kafetv.io`) foi **mantida**, removendo-se apenas `docs/webos/` (repositório exclusivo do webOS Homebrew Channel) e as referências a LG/Samsung/cotações em `docs/index.html` e `docs/pt/index.html`.

---

## 1. Avaliação de Complexidade

**Complexidade geral: BAIXA (Baixo risco / Execução rápida)**

### Por que a complexidade é baixa?
1. **Acoplamento zero no runtime Android (`app/src/` e `app/jni/`):**
   - O aplicativo Android é totalmente independente da versão web (`web/`, `webos/`, `tizen/`).
   - Nenhuma classe Java ou código C/JNI importa, lê ou depende de artefatos de LG ou Samsung. Existiam apenas **2 comentários informativos** em `app/src/io/kafetv/HomeData.java` e `app/src/io/kafetv/Place.java`.
2. **Build Android já isolado (`build.sh`):**
   - O script `build.sh` compila exclusivamente o `KafeTV.apk` (via `aapt2 → clang (NDK) → javac → d8 → zipalign → apksigner`) e não referencia `web/`, `webos/` ou `tizen/`.
3. **Pontos de acoplamento concentrados apenas em ferramental e documentação:**
   - Os únicos pontos compartilhados eram: scripts auxiliares em `tools/` (`check.sh`, `translate.py`, `make_zones.py`, `make_art.py`), o arquivo `config.example.properties`, os catálogos `app/assets/i18n/*.json`, o workflow de CI (`.github/workflows/check.yml`) e o site/documentação (`docs/`, `README*.md`, `CLAUDE.md`).

### Resumo do Impacto Quantitativo
| Categoria | Ação | Volume |
|---|---|---|
| Diretórios exclusivos LG/Samsung | **Removidos** | 4 diretórios (`web/`, `webos/`, `tizen/`, `docs/webos/`), **39 arquivos (~2,41 MB)** |
| Scripts exclusivos em `tools/` | **Removidos** | 2 arquivos (`webapp.py`, `homebrew_repo.py`) |
| Scripts compartilhados em `tools/` | **Adaptados** | 4 arquivos (`check.sh`, `translate.py`, `make_zones.py`, `make_art.py`) |
| Catálogos de tradução (`app/assets/i18n/`) | **Podados (`--prune`)** | 26 arquivos JSON (de 390 para 337 chaves; 53 chaves exclusivas do web app removidas) |
| CI/CD, Git e Config | **Adaptados** | 3 arquivos (`.github/workflows/check.yml`, `.gitignore`, `config.example.properties`) |
| Código Android (`app/src/`) | **Cosmético** | 2 comentários (`HomeData.java`, `Place.java`) |
| Documentação e Website | **Adaptados** | 5 arquivos (`README.md`, `README.pt-BR.md`, `CLAUDE.md`, `docs/index.html`, `docs/pt/index.html`) |

---

## 2. Plano de Ação Detalhado (Executado)

### Fase 1 — Remoção de Diretórios e Scripts Exclusivos
- [x] **Remover diretórios completos:**
  - `web/` (25 arquivos, ~236,9 KB) — App web ES5 compartilhado (`index.html`, `home.js`, `tv.js`, `data.js`, `strings.js`, `zones.js`, `home.css`, `icons/*`).
  - `webos/` (7 arquivos, ~56,5 KB) — Empacotador, instalador SSH, extrator de apps e serviço JS para LG webOS.
  - `tizen/` (4 arquivos, ~159,7 KB) — Empacotador e instalador SDB para Samsung Tizen.
  - `docs/webos/` (3 arquivos, ~1.960 KB) — Repositório do webOS Homebrew Channel (`apps.json`, `full_description.html`, `KafeTV-webos-1.0.0.ipk`).
- [x] **Remover scripts exclusivos em `tools/`:**
  - `tools/webapp.py`
  - `tools/homebrew_repo.py`

---

### Fase 2 — Limpeza dos Scripts de Ferramental (`tools/`)
- [x] **`tools/translate.py`:**
  - Removidas a constante `WEB`, as regexes `WEB_CALL` e `JS_LITERAL`, `yield from web_calls()` e as funções `web_calls()` e `web_keys()`.
  - Atualizada a docstring do topo removendo menções ao web app e `tools/webapp.py`.
- [x] **Podar os 26 catálogos de tradução (`app/assets/i18n/*.json`):**
  - Executado `py tools/translate.py --prune` (reduzindo de 390 para 337 chaves) e validado com `py tools/translate.py --check`.
- [x] **`tools/make_zones.py`:**
  - Removido o bloco que gerava `web/zones.js`, mantendo apenas a geração de `app/assets/zones.json`, e atualizada a docstring.
- [x] **`tools/make_art.py`:**
  - Removida a geração de `webos/icon.png`, `webos/largeIcon.png` e `tizen/icon.png`.
- [x] **`tools/check.sh`:**
  - Substituído o alvo `web` por `i18n` (`all|android|i18n`), removendo empacotamento webOS/Tizen, `npx acorn` e `grep` de JS/CSS antigos, mantendo `./build.sh` e `python3 tools/translate.py --check`.

---

### Fase 3 — Atualização de CI/CD, Configuração e Git
- [x] **`.github/workflows/check.yml`:**
  - Job `web` substituído por `i18n` (`name: Translations`), executando `tools/check.sh i18n`.
- [x] **`config.example.properties`:**
  - Removidas as propriedades `hide_apps=`, `shelf_apps=` e `drawer_first=false` (e ajustado o comentário de `hide_services`).
- [x] **`.gitignore`:**
  - Removidas entradas `webos-apps.local.json`, `webos-icons.local/`, `*.ipk`, `!docs/webos/KafeTV-webos-*.ipk` e `*.wgt`.

---

### Fase 4 — Limpeza Cosmética no Código Android (`app/src/`)
- [x] **`app/src/io/kafetv/HomeData.java`:** removido `, as LG and Samsung do,` do comentário sobre o offset do Open-Meteo.
- [x] **`app/src/io/kafetv/Place.java`:** removido `, the same table as LG and Samsung's web/zones.js` do Javadoc.

---

### Fase 5 — Atualização de Documentação e Website (`docs/`)
- [x] **`README.md` e `README.pt-BR.md`:** removidos badges webOS/Tizen, subtítulos, menções na seção de novidades, subseção de instalação LG/Samsung e linha na tabela de arquitetura.
- [x] **`CLAUDE.md`:** removidas seções de instalação LG/Samsung, referências a `.ipk`/`.wgt`/`TizenBrew`/`homebrew_repo.py` em Releases e todo o bloco técnico de `web/` em *The code*.
- [x] **`docs/index.html` e `docs/pt/index.html`:** atualizados títulos/metadados/kicker, removidas as abas `LG TVs` e `Samsung TVs` (`#t-lg`, `#t-samsung`, `#tab-lg`, `#tab-samsung`), removidos os chips e FAQs de LG/Samsung e referências à Binance/cotações.

---

## 3. Checklist de Validação Pós-Limpeza

1. **Validação dos catálogos de tradução:**
   ```bash
   python3 tools/translate.py --check   # no Windows: py tools/translate.py --check
   ```
2. **Varredura de referências residuais no repositório:**
   ```bash
   grep -rnEi "webos|tizen|\.ipk|\.wgt|homebrew_repo|webapp\.py|drawer_first|shelf_apps|hide_apps|show_crypto" \
     --exclude-dir=.git --exclude-dir="Action plan" .
   ```
3. **Build Android completo:**
   ```bash
   ./build.sh
   ./build.sh --generic
   ```
4. **Script unificado de verificação (CI local):**
   ```bash
   tools/check.sh
   ```
