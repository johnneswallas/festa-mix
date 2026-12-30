# Festa Mix

Mixer de festa para **PC (Windows)** e Android. Você busca músicas no YouTube, põe na fila e o app passa de uma para a outra com crossfade, sem parar.

- Dois decks (A e B): enquanto um toca, o outro já deixa a próxima música carregada.
- Adicione, reordene e remova músicas da fila com a festa rolando.
- Cole links de vídeos ou playlists inteiras, de qualquer tamanho.
- Escolha onde cada música começa e termina. Passagem automática de 1 a 30 s, botão **Mixar agora** ou crossfader na mão.
- Só áudio e capa, sem vídeo e sem anúncios. Não usa conta Google nem microG.
- Pula patrocínio, introdução e falação marcados pela comunidade [SponsorBlock](https://sponsor.ajay.app).
- Equalizador de 10 faixas com opções prontas e personalizadas, e volume até 500%.
- Nivela o volume entre as músicas (opcional).
- No PC, funciona também com as setas do teclado, Enter e a rodinha do mouse.
- A fila fica salva se o app fechar. Dá para salvar playlists com nome (fila e decks) e baixar as músicas para tocar sem internet.
- Pesquise playlists e ponha todas as músicas na fila com um clique, com ordem aleatória se quiser.
- **Sem fim**: quando a fila está acabando, entram as recomendadas do YouTube.
- Cada música tocada até o fim fica no cache do aparelho (até 1.000 músicas, sem contar as baixadas) e toca de novo sem consultar o YouTube.
- Sem internet, ou quando o YouTube limita a rede, as músicas que já estão no aparelho passam na frente para a festa não parar.
- Aba **Minhas músicas**: baixadas, cache e músicas de cada playlist, com apagar uma ou várias.
- Downloads em paralelo (2 com a festa tocando, 4 com ela parada), que continuam com a tela apagada. Nos dados móveis, o app pergunta antes.
- Música que falha 3 vezes sai da fila e vai para a lista **Não tocaram**.
- Música com bloqueio de idade ou bloqueada pelo YouTube não toca: o app avisa para escolher outra.
- No Android, a música pode continuar tocando com a câmera aberta (Ajustes).

## Baixar

Cada envio para a `main` gera uma versão em **Releases**: `.msi` para o PC e `.apk` para o Android.
Depois da primeira instalação, use **Ajustes > Procurar atualização**. O texto das novidades vem de `NOVIDADES.md`.
O Windows pode avisar que o programa é desconhecido, porque o instalador não tem assinatura paga.

## Quando o YouTube mudar

Se a busca ou as músicas pararem de funcionar, normalmente basta atualizar a versão do `NewPipeExtractor`
em `desktop/build.gradle.kts` e `app/build.gradle.kts`.

## Desenvolver

- `comum/`: busca, fila, mixagem e tela, usados nos dois apps
- `desktop/`: som e janela do PC
- `app/`: som, notificação e serviço do Android

Requer JDK 17 (e o Android SDK para o módulo `app`; use `FESTA_SO_PC=1` para ignorá-lo).

    ./gradlew :desktop:run
    ./gradlew :desktop:test                   # testes rápidos
    FESTA_ONLINE=1 ./gradlew :desktop:test    # inclui busca, áudio e passagem reais, sem som

`festa-mix.keystore` é uma chave só deste app, com senha padrão, para o Android aceitar atualizações.

## Licença

GPL-3.0, por usar o NewPipeExtractor. Uso pessoal: acessar o YouTube fora do app oficial contraria os termos do serviço.
