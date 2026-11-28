package com.supertext.sdk.v2;

import java.util.Objects;

/** The workspace and key behind the API key. */
public final class Account {
    private final String workspaceId;
    private final String workspaceName;
    private final String apiKeyName;
    private final String apiKeyPrefix;
    private final String apiKeyExpiresAt;

    /**
     * Creates the value.
     *
     * @param workspaceId workspace id
     * @param workspaceName workspace name
     * @param apiKeyName the key's name
     * @param apiKeyPrefix the key's prefix
     * @param apiKeyExpiresAt when the key expires
     */
    public Account(String workspaceId, String workspaceName, String apiKeyName, String apiKeyPrefix, String apiKeyExpiresAt) {
        this.workspaceId = workspaceId;
        this.workspaceName = workspaceName;
        this.apiKeyName = apiKeyName;
        this.apiKeyPrefix = apiKeyPrefix;
        this.apiKeyExpiresAt = apiKeyExpiresAt;
    }

    /** @return workspace id */
    public String getWorkspaceId() {
        return workspaceId;
    }

    /** @return workspace name */
    public String getWorkspaceName() {
        return workspaceName;
    }

    /** @return the key's name */
    public String getApiKeyName() {
        return apiKeyName;
    }

    /** @return the key's prefix */
    public String getApiKeyPrefix() {
        return apiKeyPrefix;
    }

    /** @return when the key expires */
    public String getApiKeyExpiresAt() {
        return apiKeyExpiresAt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Account)) {
            return false;
        }
        Account other = (Account) o;
        return Objects.equals(workspaceId, other.workspaceId)
                && Objects.equals(workspaceName, other.workspaceName)
                && Objects.equals(apiKeyName, other.apiKeyName)
                && Objects.equals(apiKeyPrefix, other.apiKeyPrefix)
                && Objects.equals(apiKeyExpiresAt, other.apiKeyExpiresAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(workspaceId, workspaceName, apiKeyName, apiKeyPrefix, apiKeyExpiresAt);
    }

    @Override
    public String toString() {
        return "Account{" + "workspaceId=" + workspaceId + ", " + "workspaceName=" + workspaceName + ", " + "apiKeyName=" + apiKeyName + ", " + "apiKeyPrefix=" + apiKeyPrefix + ", " + "apiKeyExpiresAt=" + apiKeyExpiresAt + "}";
    }
}
