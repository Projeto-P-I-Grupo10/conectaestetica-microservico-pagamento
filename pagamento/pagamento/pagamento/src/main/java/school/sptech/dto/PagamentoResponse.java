package school.sptech.dto;

import java.time.Instant;

public class PagamentoResponse {
    private String qrCodeImage;
    private String qrCode;
    private Instant dataExpiracao;

    public PagamentoResponse(String qrCodeImage, String qrCode) {
        this.qrCodeImage = qrCodeImage;
        this.qrCode = qrCode;
    }

    public PagamentoResponse(String qrCodeImage, String qrCode, Instant dataExpiracao) {
        this.qrCodeImage = qrCodeImage;
        this.qrCode = qrCode;
        this.dataExpiracao = dataExpiracao;
    }

    public String getQrCodeImage() {
        return qrCodeImage;
    }

    public void setQrCodeImage(String qrCodeImage) {
        this.qrCodeImage = qrCodeImage;
    }

    public String getQrCode() {
        return qrCode;
    }

    public void setQrCode(String qrCode) {
        this.qrCode = qrCode;
    }

    public Instant getDataExpiracao() {
        return dataExpiracao;
    }

    public void setDataExpiracao(Instant dataExpiracao) {
        this.dataExpiracao = dataExpiracao;
    }
}
