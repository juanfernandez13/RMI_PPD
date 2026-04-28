import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Interface RMI exposta por cada jogador.
 *
 * Cada processo Dara exporta uma instância de RemotePlayerImpl. O servidor
 * registra a sua no Registry sob o nome SERVICE_NAME; o cliente faz lookup,
 * obtém o stub do servidor e — durante register() — envia seu próprio stub
 * para o servidor, completando a ligação bidirecional.
 *
 * Após register(), os dois lados conhecem o stub um do outro e podem chamar
 * os métodos notify* livremente, em qualquer direção.
 *
 * Substitui o protocolo baseado em strings (PLACE:r,c / MOVE:fr,fc,tr,tc / ...)
 * que era trocado pelo TCP no projeto anterior.
 */
public interface RemotePlayer extends Remote {

    /**
     * Bootstrap da conexão. Chamado pelo cliente sobre o stub do servidor.
     *
     * @param peerName  nome a ser exibido para o jogador remoto
     * @param peerStub  stub do RemotePlayer do chamador (para callbacks)
     * @return  o nome do servidor (para o cliente exibir)
     * @throws RemoteException com mensagem "ROOM_FULL" se já existe um peer registrado
     */
    String register(String peerName, RemotePlayer peerStub) throws RemoteException;

    /** Oponente colocou uma peça na fase PLACEMENT. */
    void notifyPlace(int row, int col) throws RemoteException;

    /** Oponente moveu uma peça na fase MOVEMENT. */
    void notifyMove(int fromRow, int fromCol, int toRow, int toCol) throws RemoteException;

    /** Oponente capturou uma peça na fase CAPTURE. */
    void notifyCapture(int row, int col) throws RemoteException;

    /** Mensagem de chat enviada pelo oponente (já formatada com nome). */
    void notifyChat(String text) throws RemoteException;

    /** Oponente desistiu da partida. */
    void notifyResign() throws RemoteException;

    /** Oponente fechou a janela / cancelou a conexão. */
    void notifyDisconnect() throws RemoteException;
}
