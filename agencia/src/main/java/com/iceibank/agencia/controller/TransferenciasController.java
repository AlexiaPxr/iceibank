package com.iceibank.agencia.controller;

import com.iceibank.agencia.config.AgenciaProperties;
import com.iceibank.agencia.dto.TransferenciaRequest;
import com.iceibank.agencia.service.BullyService;
import com.iceibank.agencia.service.ClienteInterno;
import com.iceibank.agencia.service.CoordenadorService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Qualquer agencia recebe o pedido do cliente, mas quem COORDENA o 2PC e sempre
 * o lider eleito pelo Bully. Se a agencia que recebeu nao e a lider, encaminha
 * o pedido (equivale ao transferenciasController.js do roteiro).
 *
 * Respostas ao cliente: 200 com COMMIT se concluiu; 422 com ABORT e os motivos se
 * foi abortada; 503 se nao ha lider ou o coordenador esta inacessivel (nesse
 * caso nada foi aplicado, ou o 2PC resolvera sozinho).
 */
@RestController
public class TransferenciasController {

    private final BullyService bully;
    private final CoordenadorService coordenador;
    private final ClienteInterno cliente;
    private final AgenciaProperties agenciaProperties;

    public TransferenciasController(BullyService bully, CoordenadorService coordenador,
                                    ClienteInterno cliente, AgenciaProperties agenciaProperties) {
        this.bully = bully;
        this.coordenador = coordenador;
        this.cliente = cliente;
        this.agenciaProperties = agenciaProperties;
    }

    @PostMapping("/transferencias")
    public ResponseEntity<Map<String, Object>> transferir(@RequestBody TransferenciaRequest corpo) {
        if (corpo.idOrigem() < 0 || corpo.idDestino() < 0 || !(corpo.valor() > 0) || !Double.isFinite(corpo.valor())) {
            return erro(400, "Informe idOrigem, idDestino (inteiros >= 0) e valor (> 0).");
        }
        if (corpo.idOrigem() == corpo.idDestino()) {
            return erro(400, "Origem e destino devem ser diferentes.");
        }

        Integer lider = bully.obterLiderAtual();
        if (lider == null) {
            return erro(503, "Sem líder eleito no momento. Tente novamente.");
        }

        try {
            if (lider == agenciaProperties.getIdAgencia()) {
                return resposta(coordenador.coordenar(corpo.idOrigem(), corpo.idDestino(), corpo.valor()));
            }
            Map<String, Object> pedido = new LinkedHashMap<>();
            pedido.put("idOrigem", corpo.idOrigem());
            pedido.put("idDestino", corpo.idDestino());
            pedido.put("valor", corpo.valor());
            ClienteInterno.Resposta r = cliente.post(
                    agenciaProperties.urlDaAgencia(lider) + "/2pc/coordenar", pedido, 15000);
            return ResponseEntity.status(r.status()).body(r.corpo());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return erro(503, "Coordenador indisponível. Nada foi aplicado; tente novamente.");
        } catch (Exception e) {
            return erro(503, "Coordenador indisponível. Nada foi aplicado; tente novamente.");
        }
    }

    /** Rota interna: outra agencia pede para este lider coordenar. */
    @PostMapping("/2pc/coordenar")
    public ResponseEntity<Map<String, Object>> coordenarARequisicao(@RequestBody TransferenciaRequest corpo) {
        Integer lider = bully.obterLiderAtual();
        if (lider == null || lider != agenciaProperties.getIdAgencia()) {
            return erro(409, "Esta agência não é a líder.");
        }
        return resposta(coordenador.coordenar(corpo.idOrigem(), corpo.idDestino(), corpo.valor()));
    }

    private ResponseEntity<Map<String, Object>> resposta(Map<String, Object> resumo) {
        int status = "COMMIT".equals(resumo.get("resultado")) ? 200 : 422;
        return ResponseEntity.status(status).body(resumo);
    }

    private ResponseEntity<Map<String, Object>> erro(int status, String mensagem) {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("erro", mensagem);
        return ResponseEntity.status(status).body(corpo);
    }
}
