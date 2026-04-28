import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Camada de comunicação RMI — substitui a antiga Connection (TCP/sockets).
 *
 * Mantém a mesma idéia simétrica do projeto original: dois jogadores,
 * detecção automática de papel pela porta. A única diferença é o transporte:
 * em vez de readUTF()/writeUTF(), agora usamos chamadas a métodos remotos
 * sobre stubs RMI.
 *
 * DUAS FASES:
 *   Fase 1 — connect(): publica/encontra o RemotePlayer (handshake bidirecional).
 *   Fase 2 — startGame(): liga o RemotePlayerImpl ao GameWindow para receber callbacks.
 *
 * DETECÇÃO AUTOMÁTICA DE PAPEL:
 *   - Tenta criar um Registry RMI na porta informada.
 *   - Se der certo → este processo é o SERVIDOR (Jogador 1) e fica esperando register().
 *   - Se a porta já estiver ocupada → este processo é o CLIENTE (Jogador 2),
 *     faz lookup do RemotePlayer remoto e chama register() nele.
 *
 * ROOM REJECTOR:
 *   O próprio RemotePlayerImpl.register() é synchronized e rejeita
 *   chamadas posteriores com RemoteException("ROOM_FULL").
 */
public class RmiConnection {

    /** Nome usado no Registry RMI para publicar o RemotePlayer. */
    public static final String SERVICE_NAME = "DaraPlayer";

    private final String host;
    private final int    port;
    private final String myName;

    private boolean         isServer;
    private Registry        registry;     // somente no servidor
    private RemotePlayerImpl localImpl;   // objeto remoto exportado por este processo
    private RemotePlayer    peerStub;     // stub do oponente
    private String          peerName;     // nome do oponente

    private GameWindow game;
    private volatile boolean cancelled = false;

    /** Executor serial para envios — não bloqueia a EDT em chamadas RMI lentas. */
    private final ExecutorService sender = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rmi-sender");
        t.setDaemon(true);
        return t;
    });

    public RmiConnection(String host, int port, String myName) {
        this.host = host;
        this.port = port;
        this.myName = myName;
    }

    public boolean isServer()    { return isServer; }
    public String  getPeerName() { return peerName; }
    public boolean isCancelled() { return cancelled; }

    // ── Fase 1: handshake RMI ────────────────────────────────────────────────

    /**
     * Estabelece a conexão RMI. BLOQUEANTE — chamar em thread de background
     * (SwingWorker.doInBackground) para não congelar a UI.
     *
     * Fluxo servidor:
     *   1. createRegistry(port) → vira servidor
     *   2. Exporta RemotePlayerImpl e bind no Registry como SERVICE_NAME
     *   3. Aguarda peerArrived (CountDownLatch) — liberado quando register() chega
     *   4. Recupera peer stub e nome
     *
     * Fluxo cliente:
     *   1. createRegistry falha → vira cliente
     *   2. LocateRegistry.getRegistry(host, port).lookup(SERVICE_NAME) → stub do servidor
     *      (com retry de até 60 tentativas, paralelo ao retry de Socket() do projeto antigo)
     *   3. Exporta seu próprio RemotePlayerImpl
     *   4. peerStub.register(myName, mySstub) → recebe nome do servidor
     */
    public void connect(Consumer<String> statusCb) throws Exception {
        // Tenta criar Registry; se já existe, vira cliente
        try {
            registry = LocateRegistry.createRegistry(port);
            isServer = true;
        } catch (RemoteException e) {
            isServer = false;
        }

        if (isServer) {
            // Exporta na MESMA porta do Registry (multiplexação RMI)
            localImpl = new RemotePlayerImpl(myName, port);
            registry.rebind(SERVICE_NAME, localImpl);

            statusCb.accept("Porta livre — você é o Servidor. Aguardando Jogador 2 na porta " + port + "...");

            // Aguarda chegar register() do cliente, com polling para suportar cancel
            while (!cancelled) {
                if (localImpl.peerArrivedLatch().await(500, TimeUnit.MILLISECONDS)) break;
            }
            if (cancelled) {
                cleanupSilently();
                throw new InterruptedException("cancelado");
            }
            peerStub = localImpl.getPeerStub();
            peerName = localImpl.getPeerName();

        } else {
            statusCb.accept("Porta " + port + " em uso — verificando se é um servidor Dara...");

            // Retry: o servidor pode ainda não ter feito rebind
            int attempt = 0;
            while (!cancelled) {
                try {
                    Registry remoteReg = LocateRegistry.getRegistry(host, port);
                    Object obj = remoteReg.lookup(SERVICE_NAME);
                    if (!(obj instanceof RemotePlayer)) {
                        throw new Exception(
                            "A porta " + port + " está em uso por outro processo, não pelo Dara.\n"
                            + "Escolha uma porta diferente.");
                    }
                    peerStub = (RemotePlayer) obj;
                    break;
                } catch (NotBoundException | RemoteException e) {
                    if (++attempt >= 60) {
                        throw new Exception(
                            "A porta " + port + " está em uso por outro processo, não pelo Dara.\n"
                            + "Escolha uma porta diferente.");
                    }
                    Thread.sleep(1000);
                }
            }
            if (cancelled) {
                cleanupSilently();
                throw new InterruptedException("cancelado");
            }

            // Exporta o próprio objeto remoto (porta anônima — basta o servidor saber chamar)
            localImpl = new RemotePlayerImpl(myName, 0);

            // Handshake: registra-se no servidor e recebe o nome dele de volta
            try {
                peerName = peerStub.register(myName, localImpl);
            } catch (RemoteException e) {
                cleanupSilently();
                if (e.getMessage() != null && e.getMessage().contains("ROOM_FULL")) {
                    throw new RoomFullException();
                }
                throw new Exception("Erro ao registrar no servidor Dara: " + e.getMessage());
            }
            statusCb.accept("Conectado como Jogador 2. Oponente: " + peerName);
        }
    }

    // ── Fase 2: liga ao GameWindow ───────────────────────────────────────────

    /** Vincula a Connection ao GameWindow — a partir daqui callbacks têm destino. */
    public void startGame(GameWindow g) {
        this.game = g;
        if (localImpl != null) localImpl.bindGameWindow(g);
    }

    // ── Envio (chamado pela EDT, executa em thread separada) ─────────────────

    public void sendPlace(int row, int col) {
        sender.submit(() -> {
            try { peerStub.notifyPlace(row, col); }
            catch (RemoteException e) { handleSendError(e); }
        });
    }

    public void sendMove(int fr, int fc, int tr, int tc) {
        sender.submit(() -> {
            try { peerStub.notifyMove(fr, fc, tr, tc); }
            catch (RemoteException e) { handleSendError(e); }
        });
    }

    public void sendCapture(int row, int col) {
        sender.submit(() -> {
            try { peerStub.notifyCapture(row, col); }
            catch (RemoteException e) { handleSendError(e); }
        });
    }

    public void sendChat(String text) {
        sender.submit(() -> {
            try { peerStub.notifyChat(text); }
            catch (RemoteException e) { handleSendError(e); }
        });
    }

    public void sendResign() {
        sender.submit(() -> {
            try { peerStub.notifyResign(); }
            catch (RemoteException e) { handleSendError(e); }
        });
    }

    private void handleSendError(RemoteException e) {
        if (cancelled) return;
        System.err.println("Erro RMI ao enviar: " + e.getMessage());
        if (game != null) game.onDisconnected();
    }

    // ── Cancelamento / cleanup ───────────────────────────────────────────────

    /**
     * Cancela a conexão: avisa o oponente, derruba o objeto remoto e o Registry.
     * Idempotente — chamadas após a primeira são no-op.
     */
    public synchronized void cancel() {
        if (cancelled) return;
        cancelled = true;

        // Notifica o peer com timeout curto (pode estar inacessível)
        if (peerStub != null) {
            Thread t = new Thread(() -> {
                try { peerStub.notifyDisconnect(); } catch (Exception ignored) {}
            }, "rmi-disconnect-notify");
            t.setDaemon(true);
            t.start();
            try { t.join(1500); } catch (InterruptedException ignored) {}
        }

        cleanupSilently();
    }

    /** Encerra o executor e desexporta os objetos RMI. Erros suprimidos. */
    private void cleanupSilently() {
        try { sender.shutdownNow(); } catch (Exception ignored) {}
        try {
            if (registry != null && localImpl != null) {
                try { registry.unbind(SERVICE_NAME); } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        try {
            if (localImpl != null) UnicastRemoteObject.unexportObject(localImpl, true);
        } catch (Exception ignored) {}
        try {
            if (registry != null && isServer) UnicastRemoteObject.unexportObject(registry, true);
        } catch (Exception ignored) {}
    }

    /** Sinaliza sala cheia detectada via register() rejeitado. */
    public static class RoomFullException extends Exception {
        public RoomFullException() { super("ROOM_FULL"); }
    }
}
