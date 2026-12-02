import { request } from "../request";

export type ApiScope = "read" | "message";

export interface ApiToken {
  token_id: string;
  name: string;
  /** The start of the token, to tell tokens apart. */
  prefix: string;
  scopes: ApiScope[];
  /** Bots the token may use; null means every Bot the owner has. */
  agent_ids: string[] | null;
  expires_at: number | null;
  last_used_at: number | null;
  paused: boolean;
  created_at: number;
}

export interface CreatedApiToken extends ApiToken {
  /** The full token, returned only when it is created. */
  token: string;
}

export interface CreateApiTokenBody {
  name: string;
  scopes: ApiScope[];
  agent_ids?: string[] | null;
  expires_in_days?: 7 | 30 | 90 | 365 | null;
}

export const apiTokensApi = {
  list: () => request<ApiToken[]>("/api-tokens"),
  create: (body: CreateApiTokenBody) =>
    request<CreatedApiToken>("/api-tokens", {
      method: "POST",
      body: JSON.stringify(body),
    }),
  update: (tokenId: string, body: { name?: string; paused?: boolean }) =>
    request<ApiToken>(`/api-tokens/${encodeURIComponent(tokenId)}`, {
      method: "PATCH",
      body: JSON.stringify(body),
    }),
  revoke: (tokenId: string) =>
    request<void>(`/api-tokens/${encodeURIComponent(tokenId)}`, {
      method: "DELETE",
    }),
};
