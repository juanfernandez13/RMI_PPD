# Dara — Jogo de Tabuleiro via RMI

Implementação do jogo **Dara** (estratégia africana de origem nigeriana) para dois jogadores em máquinas diferentes, comunicando-se via **Java RMI (Remote Method Invocation)**.

---

## Sobre o Jogo

| Propriedade         | Valor                              |
|---------------------|------------------------------------|
| Tabuleiro           | 5 linhas × 6 colunas (interseções) |
| Peças por jogador   | 12                                 |
| Condição de vitória | Oponente fica com apenas 2 peças   |
| Fases               | Colocação → Movimentação → Captura |

### Fases

1. **Colocação** — jogadores alternam colocando 1 peça por turno. **Proibido** formar trio (3 em linha) nessa fase.
2. **Movimentação** — cada turno move 1 peça para casa adjacente (horizontal ou vertical). Movimento que formaria **4 ou mais** em linha é bloqueado.
3. **Captura** — ao formar exatamente 3 em linha na movimentação, o jogador remove 1 peça adversária.
4. **Fim de jogo** — quando um jogador chega a 2 peças, o outro vence.

---

## Arquitetura do Projeto

```text
dara/
├── src/
│   ├── Dara.java              — Ponto de entrada, tela de conexão (host/porta/nome)
│   ├── RmiConnection.java     — Camada RMI: cria/encontra Registry, exporta o objeto remoto
│   ├── RemotePlayer.java      — Interface Remote (contrato RMI)
│   ├── RemotePlayerImpl.java  — UnicastRemoteObject: recebe callbacks do oponente
│   ├── GameLogic.java         — Estado do tabuleiro e regras (sem UI)
│   ├── GameWindow.java        — Janela principal: UI, callbacks tipados, cliques
│   └── BoardPanel.java        — Renderização gráfica do tabuleiro e peças
├── Makefile
├── executar.sh                — Script de execução (Linux/macOS)
├── executar.bat               — Script de execução (Windows)
└── README.md
```

### Responsabilidade de cada arquivo

| Arquivo                  | Papel                                                                |
|--------------------------|----------------------------------------------------------------------|
| `Dara.java`              | Exibe o formulário de conexão e dispara o handshake RMI              |
| `RmiConnection.java`     | Cria/localiza o Registry RMI; faz o handshake servidor/cliente       |
| `RemotePlayer.java`      | Interface Remote — define os métodos remotos chamados pelo oponente  |
| `RemotePlayerImpl.java`  | Implementação exportada — recebe as chamadas e repassa ao GameWindow |
| `GameLogic.java`         | Armazena o estado do tabuleiro e valida as regras do jogo            |
| `GameWindow.java`        | Janela principal: trata callbacks remotos e eventos de clique        |
| `BoardPanel.java`        | Desenha o tabuleiro, peças, dicas visuais e overlay de espera        |

---

## O que é RMI?

**RMI (Remote Method Invocation)** é um mecanismo Java que permite chamar **métodos de objetos que estão em outra JVM** como se fossem locais. A complexidade de rede (serialização, sockets, marshalling) fica oculta — você só chama `peer.notifyMove(2, 3, 2, 4)` e a chamada cruza a rede.

```text
Jogador A (JVM 1)                       Jogador B (JVM 2)
RemotePlayerImpl --bind--> Registry      lookup --------> stub do A
        ^                                                    |
        |                                                    v
    chamada chega <----- rede TCP/RMI ----- peer.notifyMove(2,3,2,4)
        |
GameWindow.onRemoteMove(...)
```

Componentes principais:

| Componente              | Função                                                              |
|-------------------------|---------------------------------------------------------------------|
| `Remote` (interface)    | Marca métodos chamáveis remotamente. Cada método declara `RemoteException`. |
| `UnicastRemoteObject`   | Superclasse do objeto exportado — cuida do listener TCP, threads, marshalling. |
| `Registry`              | "Lista telefônica" RMI: mapeia nomes (string) → stubs.              |
| `LocateRegistry`        | API para criar (`createRegistry`) ou encontrar (`getRegistry`) um Registry. |
| `Stub`                  | Proxy local que representa o objeto remoto. Chamadas no stub viram chamadas pela rede. |

---

## Detecção Automática Servidor/Cliente

Não há configuração manual de quem é servidor. O código tenta criar um `Registry` na porta informada:

```java
try {
    registry = LocateRegistry.createRegistry(port); // tenta ocupar a porta
    isServer = true;                                // sucesso -> sou o servidor
} catch (RemoteException e) {
    isServer = false;                               // porta ocupada -> sou o cliente
}
```

**Quem abrir o programa primeiro vira servidor. Quem abrir depois vira cliente.**

---

## Comunicação via RMI

### Duas Fases de Conexão

| Fase | Método           | Descrição                                                         |
|------|------------------|-------------------------------------------------------------------|
| 1    | `connect(cb)`    | Cria/localiza Registry, exporta objeto remoto e troca stubs (bloqueante, roda em SwingWorker) |
| 2    | `startGame(gw)`  | Liga o `RemotePlayerImpl` ao `GameWindow` — callbacks passam a chegar |

### Handshake

```text
Servidor: createRegistry(port)
          rebind("DaraPlayer", localImpl)
          [aguarda CountDownLatch...]

Cliente:  getRegistry(host, port).lookup("DaraPlayer")  --> stub do servidor
          UnicastRemoteObject.exportObject(localImpl)
          serverStub.register(myName, mySstub)          --> retorna nome do servidor

Servidor: register() recebe -> guarda peerStub e peerName
          countDown() libera connect() do servidor
```

Após esse handshake, **ambos têm o stub do oponente** e podem chamar métodos diretamente nos dois sentidos.

### Interface Remota

```java
public interface RemotePlayer extends Remote {
    String register(String peerName, RemotePlayer peerStub) throws RemoteException;
    void notifyPlace(int row, int col)                        throws RemoteException;
    void notifyMove(int fr, int fc, int tr, int tc)           throws RemoteException;
    void notifyCapture(int row, int col)                      throws RemoteException;
    void notifyChat(String text)                              throws RemoteException;
    void notifyResign()                                       throws RemoteException;
    void notifyDisconnect()                                   throws RemoteException;
}
```

| Método              | Direção         | Significado                                |
|---------------------|-----------------|--------------------------------------------|
| `register`          | Cliente→Servidor| Bootstrap (entrega o stub do cliente)      |
| `notifyPlace`       | Ambos           | Colocou peça na fase PLACEMENT             |
| `notifyMove`        | Ambos           | Moveu peça na fase MOVEMENT                |
| `notifyCapture`     | Ambos           | Capturou peça adversária na fase CAPTURE   |
| `notifyChat`        | Ambos           | Mensagem de chat                           |
| `notifyResign`      | Ambos           | Desistência da partida                     |
| `notifyDisconnect`  | Ambos           | Encerrou conexão (fechar janela / cancel)  |

Comparado com a versão socket (que usava strings com prefixo `"PLACE:r,c"`), agora cada operação é um **método tipado** — o compilador valida assinaturas e o código fica mais legível.

### Sala Cheia (Limite de 2 Jogadores)

O método `register()` é `synchronized` em `RemotePlayerImpl`. A primeira chamada bem-sucedida grava o `peerStub`; chamadas posteriores (3º, 4º jogador...) são rejeitadas com `RemoteException("ROOM_FULL")`. O cliente captura essa exceção e exibe "Sala cheia".

```java
public synchronized String register(String peerName, RemotePlayer peerStub) throws RemoteException {
    if (this.peerStub != null) throw new RemoteException("ROOM_FULL");
    this.peerStub = peerStub;
    this.peerName = peerName;
    peerArrived.countDown();
    return ownerName;
}
```

---

## Estado Determinístico (Sincronização sem servidor central)

Cada jogador mantém sua própria instância de `GameLogic` localmente. Nenhum envia o tabuleiro inteiro — apenas **a ação realizada**:

```text
Jogador A                                Jogador B
board[5][6] = { estado atual }           board[5][6] = { estado identico }
     |                                        |
logic.place(2,3)                         logic.place(2,3)
peer.notifyPlace(2,3)  ── chamada RMI ──> onRemotePlace(2,3)
     |                                        |
board[5][6] = { novo estado }            board[5][6] = { novo estado identico }
```

**Funciona porque:** RMI preserva ordem em chamadas seriais (o executor de envio é single-thread), e o jogo é turn-based (só um age por vez). Ambos aplicam as mesmas operações na mesma sequência → mesmo resultado.

| Tipo de jogo     | Quem decide               | O que trafega                  | Risco                       |
|------------------|---------------------------|--------------------------------|-----------------------------|
| Dara (turn-based)| Cada cliente localmente   | Só a ação (`notifyPlace(2,3)`) | Nenhum (RMI ordenado + turn)|
| FPS / tempo real | Servidor autoritativo     | Estado completo ou delta       | Alto sem servidor central   |

---

## Threads

| Thread                          | Criada em             | Função                                          |
|---------------------------------|-----------------------|-------------------------------------------------|
| **EDT** (Event Dispatch Thread) | Swing                 | Toda UI, cliques, lógica do jogo                |
| **SwingWorker**                 | `Dara.java`           | `connect()` bloqueante sem travar a UI          |
| **rmi-sender** (daemon)         | `RmiConnection.java`  | Executor serial — envia notify* sem bloquear EDT|
| **Pool RMI**                    | JVM RMI runtime       | Recebe chamadas remotas (`notify*`)             |

Os métodos `onRemote*` em `GameWindow` são chamados em threads do pool RMI — **NÃO** na EDT. Por isso cada um envolve seu corpo em `SwingUtilities.invokeLater()`:

```java
public void onRemotePlace(int row, int col) {
    SwingUtilities.invokeLater(() -> {
        logic.place(row, col);
        refreshAll();
    });
}
```

### Fluxo Completo de um Movimento

```text
[Jogador A clica celula (2,3)]
        |
   BoardPanel.mouseClicked()  -- converte pixel -> (row, col)
        |
   GameWindow.onBoardClick()  -- valida: e minha vez? fase correta?
        |
   GameLogic.canPlace(2,3) OK
        |
   GameLogic.place(2,3)             -- atualiza tabuleiro local
   connection.sendPlace(2,3)        -- submete ao executor rmi-sender
   refreshAll() -> repaint()              |
                                          v
                                rmi-sender thread:
                                peerStub.notifyPlace(2,3) ────[chamada RMI]────┐
                                                                                v
                                                                  Pool RMI no Jogador B
                                                                  RemotePlayerImpl.notifyPlace
                                                                          |
                                                                   game.onRemotePlace(2,3)
                                                                          |
                                                                  invokeLater -> EDT do B
                                                                          |
                                                                   GameLogic.place(2,3)
                                                                   refreshAll() -> repaint()
```

---

## RMI vs Sockets TCP

| Característica          | Sockets TCP (versão anterior)        | RMI (versão atual)                       |
|-------------------------|--------------------------------------|------------------------------------------|
| Mensagens               | Strings com prefixo (`PLACE:2,3`)    | Métodos tipados (`notifyPlace(2,3)`)     |
| Serialização            | Manual (split, parseInt)             | Automática (parâmetros Java)             |
| Verificação em compilação| Nenhuma — typo só falha em runtime  | Compilador valida assinaturas            |
| Loop de leitura         | Thread própria com `readUTF()`       | Pool RMI gerenciado pela JVM             |
| Múltiplos métodos       | `dispatch()` baseado em string       | Cada método é uma entrada separada       |
| Acoplamento             | Lógico (formato textual combinado)   | Sintático (interface Java compartilhada) |

---

## Como Executar

### Pré-requisito

Java 21 (recomendado) ou Java 14+.

### Compilar e gerar JAR

```bash
# Linux/macOS
make jar

# Windows (sem make)
mkdir build
javac -encoding UTF-8 -d build src/*.java
echo Main-Class: Dara > manifest.txt
jar cfm dara.jar manifest.txt -C build .
```

### Executar

```bash
# Linux/macOS
./executar.sh

# Windows
executar.bat

# Ou direto
java -jar dara.jar
```

### Rodando em máquinas diferentes

O Jogador 2 deve informar o **IP da máquina do Jogador 1** no campo "Host do servidor". Ambos usam a mesma porta.

> **Atenção (RMI em máquinas diferentes):** o RMI envia stubs com o hostname que a JVM resolve via `InetAddress.getLocalHost()`. Se o nome resolver para um endereço inacessível pelo cliente (por ex. `127.0.1.1` em algumas distros Linux), os callbacks falham. Solução: subir o servidor com a JVM informando o IP externo:
>
> ```bash
> java -Djava.rmi.server.hostname=192.168.0.10 -jar dara.jar
> ```

---

## Funcionalidades

- [x] Detecção automática servidor/cliente (quem criar o Registry primeiro vira servidor)
- [x] Handshake RMI bidirecional (troca de stubs e nomes via `register()`)
- [x] Fase de colocação com bloqueio de trio
- [x] Fase de movimentação com bloqueio de quarteto ou mais
- [x] Sistema de captura ao formar trio na movimentação
- [x] Estado determinístico — sem servidor central de lógica
- [x] Chat em tempo real entre os jogadores
- [x] Desistência com aviso ao oponente
- [x] Indicação de vencedor com motivo
- [x] Limite de 2 jogadores por sala (`register()` synchronized + `ROOM_FULL`)
- [x] Retorno ao menu após fim de partida
- [x] Retentativa automática de `lookup()` (cliente)
- [x] Interface Swing com dicas visuais, hover e overlay de espera
