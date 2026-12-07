package school.sptech.messaging;

import com.mercadopago.exceptions.MPApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import school.sptech.dto.PagamentoCriadoMessage;
import school.sptech.service.PagamentoService;

@Component
public class PagamentoConsumer {

    private static final Logger log = LoggerFactory.getLogger(PagamentoConsumer.class);

    private final PagamentoService service;

    public PagamentoConsumer(PagamentoService service) {
        this.service = service;
    }

    @RabbitListener(queues = "${app.rabbitmq.queue.pagamento-criado}")
    public void consumirPagamentoCriado(PagamentoCriadoMessage mensagem) {
        log.info("[PAGAMENTO] Mensagem recebida da fila: idCurso={} idUsuario={}",
                mensagem.idCurso(), mensagem.idUsuario());
        try {
            service.processarPagamentoCriado(mensagem);
        } catch (IllegalStateException | IllegalArgumentException e) {
            // Erro de negocio / mensagem invalida: reprocessar nao resolve.
            // Descarta a mensagem (sem requeue) para nao entrar em loop infinito.
            log.warn("[PAGAMENTO] Mensagem descartada (erro de negócio) para idCurso={} idUsuario={}: {}",
                    mensagem.idCurso(), mensagem.idUsuario(), e.getMessage());
            throw new AmqpRejectAndDontRequeueException(e.getMessage(), e);
        } catch (MPApiException e) {
            if (ehRecusaDefinitiva(e.getStatusCode())) {
                log.warn("[PAGAMENTO] Mercado Pago recusou o PIX (status {}) para idCurso={} idUsuario={}; mensagem enviada para a DLQ",
                        e.getStatusCode(), mensagem.idCurso(), mensagem.idUsuario());
                throw new AmqpRejectAndDontRequeueException("Mercado Pago recusou o PIX (status " + e.getStatusCode() + ")", e);
            }
            log.error("[PAGAMENTO] Erro temporário do Mercado Pago (status {}) para idCurso={} idUsuario={}",
                    e.getStatusCode(), mensagem.idCurso(), mensagem.idUsuario(), e);
            throw new RuntimeException("Falha ao processar pagamento.criado", e);
        } catch (Exception e) {
            log.error("[PAGAMENTO] Falha ao processar pagamento.criado para idCurso={} idUsuario={}",
                    mensagem.idCurso(), mensagem.idUsuario(), e);
            throw new RuntimeException("Falha ao processar pagamento.criado", e);
        }
    }

    static boolean ehRecusaDefinitiva(int statusCode) {
        return statusCode >= 400 && statusCode < 500 && statusCode != 408 && statusCode != 429;
    }
}
