package school.sptech.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Evento publicado em pagamentos.exchange (routing key pagamento.aprovado) quando um
 * pagamento passa para aprovado. A plataforma consome e envia o e-mail de confirmação.
 *
 * <p>Leva só identificadores: a plataforma busca nome, e-mail, curso e turma no momento
 * do envio.</p>
 */
public record PagamentoAprovadoMessage(
        Long idPagamento,
        Long idTurma,
        Long idUsuario,
        BigDecimal valor,
        OffsetDateTime dataAprovacao
) {
}
