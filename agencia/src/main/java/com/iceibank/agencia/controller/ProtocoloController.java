package com.iceibank.agencia.controller;

import com.iceibank.agencia.config.AgenciaProperties;
import com.iceibank.agencia.service.EstadoDuravel;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Rotas internas do protocolo 2PC (protegidas pelo token interno). Nesta parte
 * existe so a consulta do estado das transacoes; as rotas de preparar/decidir
 * entram nas Partes B e C.
 */
@RestController
@RequestMapping("/2pc")
public class ProtocoloController {

    private final EstadoDuravel estado;
    private final AgenciaProperties agenciaProperties;

    public ProtocoloController(EstadoDuravel estado, AgenciaProperties agenciaProperties) {
        this.estado = estado;
        this.agenciaProperties = agenciaProperties;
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
