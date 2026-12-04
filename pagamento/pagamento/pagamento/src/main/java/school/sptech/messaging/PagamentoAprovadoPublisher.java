package school.sptech.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import school.sptech.dto.PagamentoAprovadoMessage;

/**
 * Publica o evento pagamento.aprovado, consumido pela plataforma para enviar o e-mail
 * de confirmação ao aluno.
 */
@Component
public class PagamentoAprovadoPublisher {

    private static final Logger log = LoggerFactory.getLogger(PagamentoAprovadoPublisher.class);

    private final RabbitTemplate rabbitTemplate;
    private final String exchange;
    private final String routingKey;

    public PagamentoAprovadoPublisher(
            RabbitTemplate rabbitTemplate,
            @Value("${app.rabbitmq.exchange}") String exchange,
            @Value("${app.rabbitmq.routingkey.pagamento-aprovado}") String routingKey) {
        this.rabbitTemplate = rabbitTemplate;
        this.exchange = exchange;
        this.routingKey = routingKey;
    }

    /**
     * Não lança exceção: uma falha ao publicar não pode quebrar a consulta de status
     * do front nem o webhook. Nesse caso o e-mail de confirmação desse pagamento
     * não é enviado (não há outbox).
     */
    public void publicar(PagamentoAprovadoMessage mensagem) {
        try {
            rabbitTemplate.convertAndSend(exchange, routingKey, mensagem);
            log.info("[PAGAMENTO] Evento {} publicado para idPagamento={}", routingKey, mensagem.idPagamento());
        } catch (AmqpException e) {
            log.error("[PAGAMENTO] Falha ao publicar {} para idPagamento={}; o e-mail de confirmação não será enviado",
                    routingKey, mensagem.idPagamento(), e);
        }
    }
}
