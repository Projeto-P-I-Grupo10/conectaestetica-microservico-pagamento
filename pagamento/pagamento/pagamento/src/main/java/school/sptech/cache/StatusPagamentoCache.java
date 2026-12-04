package school.sptech.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Cache no Redis do status do pagamento PIX mais recente de cada par (turma, usuário).
 *
 * <p>O front consulta o status a cada 5 s enquanto o QR Code está válido. Sem cache,
 * cada consulta faz um SELECT, uma chamada HTTP ao Mercado Pago e um UPDATE.</p>
 *
 * <p>Os valores são guardados em minúsculas ("pending", "approved", "expired"...),
 * o mesmo formato que o endpoint de status já devolvia.</p>
 *
 * <p>O Redis é só uma otimização: qualquer falha de acesso é registrada em log e
 * tratada como "não está em cache", para o fluxo seguir pelo banco/Mercado Pago.</p>
 */
@Component
public class StatusPagamentoCache {

    private static final Logger log = LoggerFactory.getLogger(StatusPagamentoCache.class);

    private static final String PREFIXO_CHAVE = "pagamento:status:";

    /**
     * Status que não mudam mais depois de atingidos. "expired" é gravado pelo webhook
     * quando o Mercado Pago cancela o PIX por expiração.
     */
    public static final Set<String> STATUS_FINAIS = Set.of(
            "approved", "cancelled", "expired", "rejected", "refunded", "charged_back");

    private final StringRedisTemplate redis;
    private final Duration ttlPendente;
    private final Duration ttlFinal;

    public StatusPagamentoCache(
            StringRedisTemplate redis,
            @Value("${app.cache.status-pagamento.ttl-pendente-segundos:15}") long ttlPendenteSegundos,
            @Value("${app.cache.status-pagamento.ttl-final-minutos:60}") long ttlFinalMinutos) {
        this.redis = redis;
        this.ttlPendente = Duration.ofSeconds(ttlPendenteSegundos);
        this.ttlFinal = Duration.ofMinutes(ttlFinalMinutos);
    }

    public static boolean ehFinal(String status) {
        return status != null && STATUS_FINAIS.contains(normalizar(status));
    }

    public Optional<String> buscar(Long idTurma, Long idUsuario) {
        String chave = chave(idTurma, idUsuario);
        try {
            String status = redis.opsForValue().get(chave);
            log.debug("[CACHE] {} {}", status != null ? "HIT" : "MISS", chave);
            return Optional.ofNullable(status);
        } catch (DataAccessException e) {
            log.warn("[CACHE] Redis indisponível ao ler {}: {}", chave, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Grava sobrescrevendo o que estiver no cache. Usado pelo webhook, que traz o
     * status mais novo que existe.
     */
    public void salvar(Long idTurma, Long idUsuario, String status) {
        if (status == null) {
            return;
        }
        String chave = chave(idTurma, idUsuario);
        String valor = normalizar(status);
        try {
            redis.opsForValue().set(chave, valor, ttlPara(valor));
        } catch (DataAccessException e) {
            log.warn("[CACHE] Redis indisponível ao gravar {}: {}", chave, e.getMessage());
        }
    }

    /**
     * Grava só se a chave ainda não existir e devolve o valor que ficou no cache.
     *
     * <p>Usado depois de consultar o Mercado Pago. Se o webhook gravou um status
     * enquanto esperávamos a resposta, o do webhook é mais novo e prevalece.</p>
     */
    public String salvarSeAusente(Long idTurma, Long idUsuario, String status) {
        if (status == null) {
            return null;
        }
        String chave = chave(idTurma, idUsuario);
        String valor = normalizar(status);
        try {
            Boolean gravou = redis.opsForValue().setIfAbsent(chave, valor, ttlPara(valor));
            if (Boolean.TRUE.equals(gravou)) {
                return valor;
            }
            String atual = redis.opsForValue().get(chave);
            return atual != null ? atual : valor;
        } catch (DataAccessException e) {
            log.warn("[CACHE] Redis indisponível ao gravar {}: {}", chave, e.getMessage());
            return valor;
        }
    }

    public void remover(Long idTurma, Long idUsuario) {
        String chave = chave(idTurma, idUsuario);
        try {
            redis.delete(chave);
        } catch (DataAccessException e) {
            log.warn("[CACHE] Redis indisponível ao remover {}: {}", chave, e.getMessage());
        }
    }

    private Duration ttlPara(String statusNormalizado) {
        return STATUS_FINAIS.contains(statusNormalizado) ? ttlFinal : ttlPendente;
    }

    private static String chave(Long idTurma, Long idUsuario) {
        return PREFIXO_CHAVE + idTurma + ":" + idUsuario;
    }

    private static String normalizar(String status) {
        return status.trim().toLowerCase(Locale.ROOT);
    }
}
