---
description: Padrão obrigatório para commits, branches, validações e push no repositório Kafe TV
alwaysApply: true
---

# Regras de Git, Commits e Push

Antes de executar qualquer comando `git commit`, `git checkout -b` ou `git push`, siga rigorosamente estas regras:

## 1. Validação Obrigatória Pré-Push
- Antes de qualquer `git push`, rode `./tools/check.sh` (valida o build Google TV e `translate.py --check`) e `./build.sh` (deve terminar com `Built KafeTV.apk`).
- Nunca faça push se algum check falhar.

## 2. Padrão de Mensagem de Commit (Conventional Commits)
Todas as mensagens de commit DEVEM seguir o formato:
`<tipo>(<escopo opcional>): <descrição curta no imperativo>`

### Tipos permitidos:
- **feat**: Nova funcionalidade ou melhoria visível para o usuário (ex: `feat(home): add top shelf parallax animation`)
- **fix**: Correção de bug ou comportamento quebrado (ex: `fix(calendar): resolve holiday region filtering`)
- **refactor**: Alteração de código que não corrige bug nem adiciona feature (ex: `refactor(ui): simplify focus navigation logic`)
- **style**: Formatação, espaços, lint, CSS/XML visual sem mudança de lógica (ex: `style(drawer): adjust overscan margins`)
- **chore**: Manutenção, atualização de dependências, configs, build (ex: `chore(build): update gradle wrapper`)
- **docs**: Alterações apenas em documentação, README ou regras (ex: `docs: update README.pt-BR.md`)
- **perf**: Melhoria de performance ou consumo de memória (ex: `perf(launcher): optimize app icon caching`)
- **test**: Adição ou ajuste de testes automatizados (ex: `test(home): add unit tests for focus rules`)

### Regras da descrição:
- Use inglês técnico direto e no modo imperativo (`add`, `fix`, `remove`, `update`, nunca `added` ou `fixed`).
- Não coloque ponto final no título do commit.
- Primeira letra da descrição em minúsculo após os dois pontos.
- Se a alteração for grande, pule uma linha após o título e liste os detalhes em bullet points curtos.

## 3. Regras de Branch e Push
- **Nunca faça push direto na `main`** a menos que eu peça explicitamente.
- **Idioma e formato obrigatórios:** Todo nome de branch DEVE ser em **inglês**, minúsculo, separado por hífen (`kebab-case`), seguindo rigorosamente o padrão `<tipo>/<short-english-name>` (regex: `^(feat|fix|refactor|style|chore|docs|perf|test)/[a-z0-9-]+$`), como `feat/kafe-tv-settings`, `fix/dpad-focus`, `refactor/home-layout`, `docs/update-readme`.
- **Proibido:** Nomes em português, `snake_case` (underscores `_`), letras maiúsculas, acentos ou branches sem o prefixo `<tipo>/`.
- **Branches automáticas de worktree:** Antes do primeiro `git commit` ou `git push`, rode `git branch --show-current`. Se a branch atual não seguir o padrão acima (por exemplo, uma branch gerada automaticamente pelo worktree em `snake_case` ou em português), renomeie-a imediatamente com `git branch -m <tipo>/<short-english-name>` antes de commitar ou fazer push.
- Antes de rodar `git push`, rode `git status` e `git diff --staged` para garantir que `config.properties`, `*.keystore` ou arquivos temporários não estão indo junto.
- Agrupe alterações lógicas em commits pequenos e claros em vez de um único commit gigante.