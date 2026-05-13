package com.email_writer_sb.app;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.http.HttpStatusCode;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.Map;

import reactor.core.publisher.Mono;

@Service
@Slf4j
public class EmailGeneratorService {

    private final WebClient webClient;
    private final String geminiApiUrl;
    private final String geminiApiKey;

    public EmailGeneratorService(WebClient.Builder webClientBuilder,
                                 @Value("${gemini.api.url}") String geminiApiUrl,
                                 @Value("${gemini.api.key}") String geminiApiKey) {
        this.webClient = webClientBuilder.build();
        this.geminiApiUrl = geminiApiUrl;
        this.geminiApiKey = geminiApiKey;
    }

    public String generateEmailReply(EmailRequest emailRequest){
        validateRequest(emailRequest);
        String prompt = buildPrompt(emailRequest);
        Map<String, Object> requestBody = Map.of(
                "contents", new Object[]{
                        Map.of("parts", new Object[]{
                                Map.of("text", prompt)
                        })
                }
        );
        URI geminiUri = buildGeminiUri();
        String response = webClient.post()
                .uri(geminiUri)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(requestBody)
                .retrieve()
                .onStatus(HttpStatusCode::isError, clientResponse ->
                        clientResponse.bodyToMono(String.class)
                                .defaultIfEmpty("")
                                .flatMap(body -> {
                                    log.error("Gemini API returned error status={} uri={} body={}",
                                            clientResponse.statusCode(), geminiUri, truncate(body));
                                    return Mono.error(new IllegalStateException(
                                            "Gemini API request failed with status " + clientResponse.statusCode()));
                                }))
                .bodyToMono(String.class)
                .doOnError(error -> log.error("Gemini API call failed for uri={}", geminiUri, error))
                .block();
        if (response == null || response.isBlank()) {
            log.error("Gemini API returned an empty response for uri={}", geminiUri);
            return "Error generating email reply: Gemini API returned an empty response";
        }
        return exatractResponseContent(response);
    }

    private URI buildGeminiUri() {
        if (geminiApiUrl == null || geminiApiUrl.isBlank()) {
            throw new IllegalStateException("gemini.api.url is not configured");
        }
        if (geminiApiKey == null || geminiApiKey.isBlank()) {
            throw new IllegalStateException("gemini.api.key is not configured");
        }

        String trimmedUrl = geminiApiUrl.trim();
        if (trimmedUrl.contains("{key}")) {
            return URI.create(trimmedUrl.replace("{key}", geminiApiKey.trim()));
        }
        if (trimmedUrl.contains("%s")) {
            return URI.create(String.format(trimmedUrl, geminiApiKey.trim()));
        }
        if (trimmedUrl.contains("key=")) {
            return URI.create(trimmedUrl + geminiApiKey.trim());
        }

        return UriComponentsBuilder.fromUriString(trimmedUrl)
                .queryParam("key", geminiApiKey.trim())
                .build(true)
                .toUri();
    }

    private String exatractResponseContent(String response) {
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode rootNode = mapper.readTree(response);
            JsonNode candidates = rootNode.path("candidates");
            if (candidates.isMissingNode() || !candidates.isArray() || candidates.isEmpty()) {
                return "Error generating email reply: Gemini response did not contain any candidates";
            }

            JsonNode parts = candidates.get(0)
                    .path("content")
                    .path("parts");

            if (parts.isMissingNode() || !parts.isArray() || parts.isEmpty()) {
                return "Error generating email reply: Gemini response did not contain any parts";
            }

            JsonNode textNode = parts.get(0).path("text");
            if (textNode.isMissingNode() || textNode.isNull()) {
                return "Error generating email reply: Gemini response text was empty";
            }
            String text = mapper.convertValue(textNode, String.class);
            if (text.isBlank()) {
                return "Error generating email reply: Gemini response text was empty";
            }
            return text;
        } catch (Exception e){
                log.error("Failed to parse Gemini response: {}", truncate(response), e);
                return "Error generating email reply: " + e.getMessage();
        }
    }

    private void validateRequest(EmailRequest emailRequest) {
        if (emailRequest == null) {
            throw new IllegalArgumentException("Request body is required");
        }
        if (emailRequest.getEmailContent() == null || emailRequest.getEmailContent().isBlank()) {
            throw new IllegalArgumentException("emailContent is required");
        }
    }

    private String truncate(String value) {
        if (value == null) {
            return "null";
        }
        return value.length() > 1000 ? value.substring(0, 1000) + "..." : value;
    }

    private String buildPrompt(EmailRequest emailRequest) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("Generate a professional email reply for the following email content. Please don't generate a subject line\n");
        if(emailRequest.getTone() != null && !emailRequest.getTone().isEmpty()){
            prompt.append("The tone of the email should be: ").append(emailRequest.getTone()).append("\n");
        }
        prompt.append("\n Original Email: \n").append(emailRequest.getEmailContent());
        return prompt.toString();
    }
}
