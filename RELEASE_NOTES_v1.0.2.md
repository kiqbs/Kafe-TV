# Kafe TV v1.0.2 — Release Notes

**Data:** 2026-12-02  
**Versão:** `1.0.2` (`versionCode: 3`)  
**Comparação:** `1.0.1...v1.0.2`

---

## ✨ Novidades

### Modo Lite para TV Boxes mais simples (`KafeTV-Lite.apk`)
- Novo modo de build `--lite` (e `--all` para gerar ambas as versões) em `build.sh`, produzindo o `KafeTV-Lite.apk` com suporte a partir do **Android 7.1 (API 25+)**.
- Tela inicial focada no essencial (relógio, papel de parede padrão e aplicativos), desativando TMDB, clima, AirPlay e protetor de tela para economizar memória e CPU.
- Renderização simplificada de vidro e sombras para GPUs mais fracas.
- Opções desabilitadas automaticamente ocultadas nas configurações e validação de ambos os builds no `tools/check.sh`.

### Visual, Temas e Tela Inicial
- **Papéis de parede dinâmicos em 1080p:** substituição do `wallpaper.jpg` 4K por `wallpaper_light.jpg` e `wallpaper_dark.jpg` otimizados, alternando automaticamente conforme o tema claro/escuro na tela inicial e no protetor de tela (sem véu escuro extra).
- **Relógio e tipografia refinados:** relógio da tela inicial em branco opaco sólido, espaçamento vertical padronizado e tipografia unificada (tamanho óptico Display com dígitos tabulares) para relógio, data, linha de clima e temperatura na gaveta.
- **Ícones da prateleira no modo escuro:** cartões escuros aplicados aos ícones da prateleira apenas quando o modo escuro está ativo.
- **Indicador de rolagem estilo Apple TV:** novo indicativo visual abaixo da prateleira sinalizando a gaveta inferior de aplicativos.
- **Fundo dinâmico e sinopse nas recomendações (Picks):** fundo mais nítido que acompanha o cartão em foco e exibição da sinopse do título selecionado.
- **Abertura automática da busca:** navegar para a esquerda até a aba de busca abre o modal de pesquisa automaticamente.
- **Mais cartões na tela inicial:** limites ampliados para até **4 itens em Continuar Assistindo** e **10 itens em Recomendações (Picks)**.
- **Proporção da interface ajustada:** componentes da UI redimensionados para escala `0.84x` para melhor aproveitamento da tela.

---

## 🐛 Correções

- **Configurações do sistema:** prioriza a tela de Configurações do Android TV em vez das Configurações de celular ao abrir os ajustes do sistema.
- **Botões superiores (Live TV e Entradas HDMI):** oculta por padrão os botões de Live TV e Entradas HDMI quando indisponíveis no aparelho.
- **Calendário e feriados:** corrigida a detecção de região do calendário, o filtro de feriados e a atualização da gaveta.
- **Banners de filmes:** restaurada a proporção correta dos banners com recorte central uniforme (`center-crop`), eliminando distorções.
- **Transição suave da prateleira:** atualização fluida do fundo em vidro da prateleira durante o deslizamento da gaveta inferior.

---

## 🧹 Manutenção e Documentação

- **Remoção de plataformas legadas:** removido o suporte a LG webOS e Samsung Tizen, mantendo o foco exclusivo em Android TV / Google TV.
- **Documentação atualizada:** adicionado `README.pt-BR.md` em português, atualizadas as capturas de tela da tela inicial e da gaveta inferior nos READMEs e removida a pasta estática de docs.
