package school.sptech.service;

import com.mercadopago.client.payment.PaymentClient;
import com.mercadopago.client.payment.PaymentCreateRequest;
import com.mercadopago.client.payment.PaymentPayerRequest;
import com.mercadopago.exceptions.MPApiException;
import com.mercadopago.resources.payment.Payment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import school.sptech.cache.StatusPagamentoCache;
import school.sptech.dto.PagamentoAprovadoMessage;
import school.sptech.dto.PagamentoCriadoMessage;
import school.sptech.dto.PagamentoResponse;
import school.sptech.messaging.PagamentoAprovadoPublisher;
import school.sptech.model.Pagamento;
import school.sptech.repository.IPagamentoRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

@Service
public class PagamentoService {

    private static final Logger log = LoggerFactory.getLogger(PagamentoService.class);

    private static final String STATUS_PENDENTE = "pendente";
    private static final String STATUS_ERRO = "erro";
    private static final String STATUS_APROVADO = "approved";

    private final IPagamentoRepository repository;
    private final StatusPagamentoCache statusCache;
    private final PagamentoAprovadoPublisher aprovadoPublisher;

    private final Clock relogio;

    @Value("${mercadopago.pix.expiracao-minutos:10}")
    private long expiracaoMinutos;

    /**
     * URL pública do webhook (ex.: https://host/api/webhook), enviada ao Mercado Pago
     * na criação do PIX. Vazia: o Mercado Pago só chama o webhook se ele estiver
     * configurado no painel.
     */
    @Value("${mercadopago.notification-url:}")
    private String notificationUrl;

    public PagamentoService(IPagamentoRepository repository,
                            StatusPagamentoCache statusCache,
                            PagamentoAprovadoPublisher aprovadoPublisher,
                            Clock relogio) {
        this.repository = repository;
        this.statusCache = statusCache;
        this.aprovadoPublisher = aprovadoPublisher;
        this.relogio = relogio;
    }

    public void processarPagamentoCriado(PagamentoCriadoMessage mensagem) throws Exception {
        log.info("[PAGAMENTO] Processando pagamento.criado para idCurso={} idUsuario={}",
                mensagem.idCurso(), mensagem.idUsuario());

        Pagamento pagamento = new Pagamento();
        pagamento.setIdTurma(mensagem.idCurso());
        pagamento.setIdUsuario(mensagem.idUsuario());
        pagamento.setMetodoPagamento(mensagem.metodoPagamento());
        pagamento.setValor(mensagem.valor());

        criarPagamentoPix(pagamento, mensagem.email());
    }

    /**
     * Retorna o QR Code persistido para o par (idTurma, idUsuario), usado pelo
     * polling do front. Lanca se nao houver pagamento para a chave.
     */
    public PagamentoResponse consultarQrCode(Long idTurma, Long idUsuario) {
        Pagamento pagamento = repository.findFirstByIdTurmaAndIdUsuarioOrderByIdDesc(idTurma, idUsuario)
                .orElseThrow(() -> new RuntimeException("Pagamento não encontrado"));

        return new PagamentoResponse(
                pagamento.getQrCodeBase64(),
                pagamento.getQrCode(),
                paraInstante(pagamento.getDataExpiracao()));
    }

    private Instant paraInstante(LocalDateTime gravadoNoBanco) {
        return gravadoNoBanco == null ? null : gravadoNoBanco.atZone(relogio.getZone()).toInstant();
    }

    private LocalDateTime paraColuna(Instant instante) {
        return LocalDateTime.ofInstant(instante, relogio.getZone());
    }

    public PagamentoResponse criarPagamentoPix(Pagamento pagamento, String email) throws Exception {
        if (repository.existsByIdUsuarioAndIdTurmaAndStatusIgnoreCase(
                pagamento.getIdUsuario(), pagamento.getIdTurma(), STATUS_APROVADO)) {
            throw new IllegalStateException("Curso já comprado por este usuário.");
        }

        Instant agora = Instant.now(relogio);

        boolean existePendenteValido = repository.existsByIdUsuarioAndIdTurmaAndStatusAndDataExpiracaoAfter(
                pagamento.getIdUsuario(),
                pagamento.getIdTurma(),
                STATUS_PENDENTE,
                paraColuna(agora)
        );

        if (existePendenteValido) {
            throw new IllegalStateException("Já existe um pagamento PIX pendente para este curso e usuário.");
        }

        PaymentClient client = new PaymentClient();

        PaymentPayerRequest payer = PaymentPayerRequest.builder()
                .email(email)
                .build();

        Instant expiraEm = agora.plus(expiracaoMinutos, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MILLIS);
        log.info("[PAGAMENTO] QR PIX expira em {} min (até {})", expiracaoMinutos, expiraEm);

        pagamento.setStatus(STATUS_PENDENTE);
        pagamento.setDataPagamento(paraColuna(agora));
        pagamento.setDataExpiracao(paraColuna(expiraEm));
        // salva primeiro no banco para gerar o ID
        Pagamento salvo = repository.save(pagamento);

        // A partir daqui este é o pagamento mais recente do par (turma, usuário).
        // Descarta o status em cache do PIX anterior (ex.: "expired", que fica 1 h),
        // senão o polling do PIX novo receberia o status do antigo.
        statusCache.remover(salvo.getIdTurma(), salvo.getIdUsuario());

        PaymentCreateRequest.PaymentCreateRequestBuilder requestBuilder =
                PaymentCreateRequest.builder()
                        .transactionAmount(pagamento.getValor())
                        .paymentMethodId("pix")
                        .payer(payer)
                        .dateOfExpiration(OffsetDateTime.ofInstant(expiraEm, ZoneOffset.UTC))
                        .description("Pagamento PIX teste")
                        // referencia o id do pagamento da nossa base num atributo do Mercado Pago
                        .externalReference(salvo.getId().toString());

        // Com a URL, o Mercado Pago chama o webhook quando o status muda (tem prioridade
        // sobre a URL do painel). Sem ela, a aprovação só é detectada pela consulta do front.
        if (notificationUrl != null && !notificationUrl.isBlank()) {
            requestBuilder.notificationUrl(notificationUrl);
        }

        PaymentCreateRequest request = requestBuilder.build();

        try {
            var resposta = client.create(request);
            var transactionData = resposta.getPointOfInteraction().getTransactionData();

            salvo.setIdMercadoPago(resposta.getId());
            // persiste o QR para que o polling do front consiga recupera-lo depois
            salvo.setQrCode(transactionData.getQrCode());
            salvo.setQrCodeBase64(transactionData.getQrCodeBase64());
            repository.save(salvo);

            log.info("[PAGAMENTO] PIX criado: idMercadoPago={} status={} expiraEm={}",
                    resposta.getId(), resposta.getStatus(), expiraEm);

            return new PagamentoResponse(
                    transactionData.getQrCodeBase64(),
                    transactionData.getQrCode(),
                    expiraEm);
        } catch (Exception e) {
            if (e instanceof MPApiException mpErro) {
                log.error("[PAGAMENTO] Erro do Mercado Pago (status {}): {}",
                        mpErro.getStatusCode(),
                        mpErro.getApiResponse() != null ? mpErro.getApiResponse().getContent() : null);
            }
            marcarFalhaNaCriacao(salvo);
            throw e;
        }
    }

    private void marcarFalhaNaCriacao(Pagamento salvo) {
        try {
            repository.atualizarStatusSeNaoFinal(salvo.getId(), STATUS_ERRO, StatusPagamentoCache.STATUS_FINAIS);
            log.warn("[PAGAMENTO] Falha ao criar o PIX no Mercado Pago; pagamento {} marcado como {}",
                    salvo.getId(), STATUS_ERRO);
        } catch (RuntimeException e) {
            log.error("[PAGAMENTO] Não foi possível marcar o pagamento {} como {}", salvo.getId(), STATUS_ERRO, e);
        }
    }

    /**
     * Atualiza o status a partir do webhook.
     *
     * @param dataAprovacao date_approved do Mercado Pago; usado só quando o status é APPROVED
     */
    public Pagamento atulizarStatus(String status, Long id, OffsetDateTime dataAprovacao) {
        Pagamento pagamento = repository.findById(id)
                .orElseThrow(() -> new RuntimeException("pagamento não encontrado"));

        // UPDATE condicional: só a chamada que faz a transição recebe 1 linha alterada.
        // Webhook repetido, ou chegando junto com a consulta do front, não publica de novo.
        // Status final já gravado não é sobrescrito (ex.: "cancelled" não vira "EXPIRED").
        int alterados = repository.atualizarStatusSeNaoFinal(id, status, StatusPagamentoCache.STATUS_FINAIS);
        if (alterados == 1) {
            pagamento.setStatus(status);
            if ("approved".equalsIgnoreCase(status)) {
                publicarAprovacao(pagamento, dataAprovacao);
            }
        }

        // Write-through: o webhook traz o status mais novo, então já deixa no cache
        // para o próximo polling do front não precisar ir ao Mercado Pago.
        // Só vale para o PIX mais recente do par: um webhook atrasado de um PIX
        // antigo não pode sobrescrever o status do PIX atual.
        if (ehPagamentoMaisRecente(pagamento)) {
            statusCache.salvar(pagamento.getIdTurma(), pagamento.getIdUsuario(), status);
        }

        return pagamento;
    }

    public String consultarStatusPagamento(Long idTurma, Long idUsuario) throws Exception {
        Optional<String> emCache = statusCache.buscar(idTurma, idUsuario);
        if (emCache.isPresent()) {
            return emCache.get();
        }

        Pagamento pagamento = repository.findFirstByIdTurmaAndIdUsuarioOrderByIdDesc(idTurma, idUsuario)
                .orElseThrow(() -> new RuntimeException("Pagamento não encontrado"));

        // Status final já gravado no banco (pelo webhook ou por uma consulta anterior)
        // não muda mais: não precisa perguntar ao Mercado Pago. Cobre o caso do Redis
        // ter reiniciado ou a chave ter expirado.
        if (StatusPagamentoCache.ehFinal(pagamento.getStatus())) {
            return statusCache.salvarSeAusente(idTurma, idUsuario, pagamento.getStatus());
        }

        PaymentClient client = new PaymentClient();
        Payment resposta = client.get(pagamento.getIdMercadoPago());
        String status = resposta.getStatus();

        // UPDATE condicional em vez de save(): se o webhook gravou um status final
        // enquanto esperávamos o Mercado Pago, ele não é sobrescrito. Só quem fez a
        // transição (1 linha alterada) publica a aprovação.
        int alterados = repository.atualizarStatusSeNaoFinal(pagamento.getId(), status, StatusPagamentoCache.STATUS_FINAIS);
        if (alterados == 1 && "approved".equalsIgnoreCase(status)) {
            publicarAprovacao(pagamento, resposta.getDateApproved());
        }

        return statusCache.salvarSeAusente(idTurma, idUsuario, status);
    }

    private void publicarAprovacao(Pagamento pagamento, OffsetDateTime dataAprovacao) {
        aprovadoPublisher.publicar(new PagamentoAprovadoMessage(
                pagamento.getId(),
                pagamento.getIdTurma(),
                pagamento.getIdUsuario(),
                pagamento.getValor(),
                dataAprovacao != null ? dataAprovacao : OffsetDateTime.now(relogio)));
    }

    private boolean ehPagamentoMaisRecente(Pagamento pagamento) {
        return repository.findFirstByIdTurmaAndIdUsuarioOrderByIdDesc(pagamento.getIdTurma(), pagamento.getIdUsuario())
                .map(maisRecente -> maisRecente.getId().equals(pagamento.getId()))
                .orElse(false);
    }
}
