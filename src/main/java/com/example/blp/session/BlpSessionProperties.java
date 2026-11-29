package com.example.blp.session;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "blp.session")
public class BlpSessionProperties {
    private boolean enabled = false;
    private Path cookieFile;
    private String refreshUrl = "https://data.blpprofessional.com/eapweb/authState/refresh/";
    private String verifyUrl = "https://data.blpprofessional.com/eapweb/authState/";
    private String contextUrl = "https://data.blpprofessional.com/api/securities/autocomplete/context";
    private String suggestionsUrl = "https://data.blpprofessional.com/api/securities/autocomplete/suggestions";
    private String agentUrl = "https://data.blpprofessional.com/api/ai/chatbot/a2a/";
    private String referer = "https://data.blpprofessional.com/discover/securities";
    private String userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36";
    private int connectTimeoutSeconds = 10;
    private int requestTimeoutSeconds = 20;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Path getCookieFile() {
        return cookieFile;
    }

    public void setCookieFile(Path cookieFile) {
        this.cookieFile = cookieFile;
    }

    public String getRefreshUrl() {
        return refreshUrl;
    }

    public void setRefreshUrl(String refreshUrl) {
        this.refreshUrl = refreshUrl;
    }

    public String getVerifyUrl() {
        return verifyUrl;
    }

    public void setVerifyUrl(String verifyUrl) {
        this.verifyUrl = verifyUrl;
    }

    public String getContextUrl() {
        return contextUrl;
    }

    public void setContextUrl(String contextUrl) {
        this.contextUrl = contextUrl;
    }

    public String getSuggestionsUrl() {
        return suggestionsUrl;
    }

    public void setSuggestionsUrl(String suggestionsUrl) {
        this.suggestionsUrl = suggestionsUrl;
    }

    public String getAgentUrl() {
        return agentUrl;
    }

    public void setAgentUrl(String agentUrl) {
        this.agentUrl = agentUrl;
    }

    public String getReferer() {
        return referer;
    }

    public void setReferer(String referer) {
        this.referer = referer;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public void setUserAgent(String userAgent) {
        this.userAgent = userAgent;
    }

    public int getConnectTimeoutSeconds() {
        return connectTimeoutSeconds;
    }

    public void setConnectTimeoutSeconds(int connectTimeoutSeconds) {
        this.connectTimeoutSeconds = connectTimeoutSeconds;
    }

    public int getRequestTimeoutSeconds() {
        return requestTimeoutSeconds;
    }

    public void setRequestTimeoutSeconds(int requestTimeoutSeconds) {
        this.requestTimeoutSeconds = requestTimeoutSeconds;
    }
}
