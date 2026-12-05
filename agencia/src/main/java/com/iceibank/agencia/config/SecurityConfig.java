package com.iceibank.agencia.config;

import com.iceibank.agencia.security.AutenticacaoInternaFilter;
import com.iceibank.agencia.security.JwtAuthFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final AgenciaProperties agenciaProperties;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter, AgenciaProperties agenciaProperties) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.agenciaProperties = agenciaProperties;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                // Sem sessao: cada requisicao se autentica sozinha via JWT (stateless),
                // o que é exigido para um backend particionado em varias agencias.
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/auth/login").permitAll()
                        .requestMatchers("/bully/**").permitAll()
                        // Rotas do 2PC: sem JWT; a protecao e o token interno (AutenticacaoInternaFilter).
                        .requestMatchers("/2pc/**").permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/contas").permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(new AutenticacaoInternaFilter(agenciaProperties), UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    // CORS liberado para o frontend (Parte G) conseguir chamar a API a partir
    // de outra origem (ex.: aberto via file:// ou servido em outra porta).
    private CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(List.of("*"));
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}