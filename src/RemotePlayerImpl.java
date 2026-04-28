import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.concurrent.CountDownLatch;

/**
 * Implementação do objeto remoto RMI exportado por cada processo Dara.
 *
 * Cada chamada notify* chega em uma thread do pool RMI (NÃO na EDT).
 * Esta classe apenas repassa a chamada para o GameWindow, que internamente
 * usa SwingUtilities.invokeLater() para garantir que toda manipulação de UI
 * e GameLogic aconteça na Event Dispatch Thread.
 *
 * O método register() é chamado UMA vez (do cliente para o servidor), entrega
 * o stub do peer e libera o latch — equivalente ao handshake "DARA_SERVER /
 * DARA_HELLO" da versão TCP.
 */
public class RemotePlayerImpl extends UnicastRemoteObject implements RemotePlayer {

    private final String   ownerName;          // nome de quem exportou este objeto
    private GameWindow     game;               // ligado pelo RmiConnection.startGame()
    private RemotePlayer   peerStub;           // stub do oponente (recebido em register)
    private String         peerName;           // nome do oponente
    private final CountDownLatch peerArrived = new CountDownLatch(1); // bloqueia até register()

    /**
     * @param ownerName  nome do jogador local
     * @param port       porta TCP onde exportar (0 = anônima; >0 = compartilha com Registry)
     */
    public RemotePlayerImpl(String ownerName, int port) throws RemoteException {
        super(port);
        this.ownerName = ownerName;
    }

    /** Liga este objeto ao GameWindow (após a janela ter sido construída). */
    public void bindGameWindow(GameWindow g) { this.game = g; }

    public CountDownLatch peerArrivedLatch() { return peerArrived; }
    public RemotePlayer   getPeerStub()      { return peerStub; }
    public String         getPeerName()      { return peerName; }

    // ── API remota ────────────────────────────────────────────────────────────

    /**
     * Bootstrap chamado pelo cliente sobre o stub do servidor.
     *
     * Synchronized: protege contra duas conexões simultâneas — só a primeira passa,
     * as demais recebem RemoteException("ROOM_FULL"), papel do antigo room-rejector.
     */
    @Override
    public synchronized String register(String peerName, RemotePlayer peerStub) throws RemoteException {
        if (this.peerStub != null) {
            throw new RemoteException("ROOM_FULL");
        }
        this.peerStub = peerStub;
        this.peerName = peerName;
        peerArrived.countDown(); // libera o RmiConnection.connect() do servidor
        if (game != null) game.onPeerArrived(peerName); // se a janela já existe (não é o caso normal)
        return ownerName;
    }

    @Override
    public void notifyPlace(int row, int col) throws RemoteException {
        if (game != null) game.onRemotePlace(row, col);
    }

    @Override
    public void notifyMove(int fromRow, int fromCol, int toRow, int toCol) throws RemoteException {
        if (game != null) game.onRemoteMove(fromRow, fromCol, toRow, toCol);
    }

    @Override
    public void notifyCapture(int row, int col) throws RemoteException {
        if (game != null) game.onRemoteCapture(row, col);
    }

    @Override
    public void notifyChat(String text) throws RemoteException {
        if (game != null) game.onRemoteChat(text);
    }

    @Override
    public void notifyResign() throws RemoteException {
        if (game != null) game.onRemoteResign();
    }

    @Override
    public void notifyDisconnect() throws RemoteException {
        if (game != null) game.onDisconnected();
    }
}
