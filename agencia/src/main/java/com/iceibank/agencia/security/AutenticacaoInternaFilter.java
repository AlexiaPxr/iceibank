package com.iceibank.agencia.security;

import com.iceibank.agencia.config.AgenciaProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Protege as rotas que so OUTRAS AGENCIAS deveriam chamar (equivale ao
 * autenticacaoInterna.js do roteiro): as mutacoes do Bully (POST /bully/*) e
 * todo o protocolo 2PC (/2pc/**). Exige o segredo compartilhado no cabecalho
 * x-token-interno. GET /bully/lider continua publico (o app Flutter consulta).
 */
public class AutenticacaoInternaFilter extends OncePerRequestFilter {

    public static final String CABECALHO = "x-token-interno";

    private final byte[] esperado;

    public AutenticacaoInternaFilter(AgenciaProperties propriedades) {
        this.esperado = propriedades.getTokenInterno().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String caminho = request.getRequestURI();
        if ("/2pc".equals(caminho) || caminho.startsWith("/2pc/")) {
            return false;
        }
        return !("POST".equalsIgnoreCase(request.getMethod()) && caminho.startsWith("/bully/"));
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        String recebido = request.getHeader(CABECALHO);
        // Comparacao em tempo constante: nao revela, pelo tempo de resposta, quantos caracteres batem.
        boolean valido = recebido != null
                && MessageDigest.isEqual(recebido.getBytes(StandardCharsets.UTF_8), esperado);
        if (!valido) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"erro\": \"Token interno ausente ou inválido.\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
