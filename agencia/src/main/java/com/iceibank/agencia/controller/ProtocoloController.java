package com.iceibank.agencia.controller;

import com.iceibank.agencia.config.AgenciaProperties;
import com.iceibank.agencia.service.EstadoDuravel;
import com.iceibank.agencia.service.ParticipanteService;
import com.iceibank.agencia.service.ParticipanteService.DecidirRequest;
import com.iceibank.agencia.service.ParticipanteService.PrepararRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Rotas internas do protocolo 2PC (protegidas pelo token interno, ver
 * AutenticacaoInternaFilter). Equivale ao protocoloController.js do roteiro.
 */
@RestController
@RequestMapping("/2pc")
public class ProtocoloController {

    private final EstadoDuravel estado;
    private final AgenciaProperties agenciaProperties;
    private final ParticipanteService participante;

    public ProtocoloController(EstadoDuravel estado, AgenciaProperties agenciaProperties,
                               ParticipanteService participante) {
        this.estado = estado;
        this.agenciaProperties = agenciaProperties;
        this.participante = participante;
    }

    /** Fase 1: o coordenador pergunta se este participante consegue aplicar a operacao. */
    @PostMapping("/preparar")
    public ResponseEntity<Map<String, Object>> preparar(@RequestBody PrepararRequest corpo) {
        if (corpo.txId() == null || corpo.txId().isBlank() || corpo.operacao() == null
                || corpo.operacao().tipo() == null) {
            return ResponseEntity.badRequest().body(Map.of("erro", "Informe txId e operacao (tipo, idConta, valor)."));
        }
        return ResponseEntity.ok(participante.preparar(corpo));
    }

    /** Fase 2: o coordenador comunica COMMIT ou ABORT. 409 se a transacao e desconhecida. */
    @PostMapping("/decidir")
    public ResponseEntity<Map<String, Object>> decidir(@RequestBody DecidirRequest corpo) {
        if (corpo.txId() == null || corpo.txId().isBlank()
                || !("COMMIT".equals(corpo.decisao()) || "ABORT".equals(corpo.decisao()))) {
            return ResponseEntity.badRequest().body(Map.of("erro", "Informe txId e decisao (COMMIT ou ABORT)."));
        }
        Map<String, Object> resposta = participante.decidir(corpo);
        return resposta.containsKey("erro")
                ? ResponseEntity.status(409).body(resposta)
                : ResponseEntity.ok(resposta);
    }

    /**
     * Consulta de um participante "em duvida" ao coordenador. Aborto presumido:
     * se esta agencia nao tem nenhum registro de decisao COMMIT para a transacao,
     * a resposta e ABORT. Se a transacao existe e ainda nao foi decidida, a
     * decisao vem nula (o participante continua esperando).
     */
    @GetMapping("/status/{txId}")
    public Map<String, Object> status(@PathVariable String txId) {
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("txId", txId);
        Map<String, Object> coordenacao = estado.getCoordenacoes().get(txId);
        if (coordenacao == null) {
            resposta.put("decisao", "ABORT");
        } else {
            resposta.put("decisao", coordenacao.get("decisao"));
        }
        return resposta;
    }

    @GetMapping("/transacoes")
    public Map<String, Object> transacoes() {
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("agencia", agenciaProperties.getIdAgencia());
        resposta.put("coordenacoes", estado.getCoordenacoes());
        resposta.put("participacoes", estado.getParticipacoes());
        return resposta;
    }
}
