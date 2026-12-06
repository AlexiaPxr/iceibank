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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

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
        boolean commit = "COMMIT".equals(resumo.get("resultado"));
        Map<String, Object> corpo = new LinkedHashMap<>(resumo);
        if (!commit) {
            // O app Flutter e o frontend web mostram o campo "erro" das respostas nao-2xx;
            // sem ele, uma transferencia abortada apareceria como "Erro inesperado (HTTP 422)".
            String detalhe = "";
            if (resumo.get("motivos") instanceof List<?> motivos && !motivos.isEmpty()) {
                detalhe = " Motivo: " + motivos.stream().filter(Objects::nonNull)
                        .map(String::valueOf).collect(Collectors.joining("; "));
            }
            corpo.put("erro", resumo.get("mensagem") + detalhe);
        }
        return ResponseEntity.status(commit ? 200 : 422).body(corpo);
    }

    private ResponseEntity<Map<String, Object>> erro(int status, String mensagem) {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("erro", mensagem);
        return ResponseEntity.status(status).body(corpo);
    }
}
