import AuthenticationServices
import Foundation
import UIKit

/// One field of a connector's sign-in form.
nonisolated struct ConnectorField: Identifiable, Equatable {
    enum Kind: Equatable { case text, url, email, secret, tags }
    var key: String
    var label: String
    var kind: Kind = .text
    var required = true
    var placeholder: String?
    var help: String?
    var id: String { key }
}

/// A connector kind from `GET /api/connectors/catalog`.
nonisolated struct ConnectorCatalogEntry: Identifiable, Equatable {
    /// How the phone adds it: in the browser with OAuth, with a form, or not at all (web or desktop app).
    enum Setup: Equatable { case oauth, form([ConnectorField]), web }

    var kind: String
    var name: String
    var description: String
    var authKind: String
    var color: String?
    var phase: String
    var mcpMode: String?
    var category: String
    var guideURL: String?
    var authHint: String?
    var oauthReady: Bool
    var credentialFields: [ConnectorField]
    var id: String { kind }

    static func parse(_ data: Any) -> [ConnectorCatalogEntry] {
        (data as? [[String: Any]] ?? []).compactMap { row in
            guard let kind = row["kind"] as? String, !kind.isEmpty else { return nil }
            let fields = (row["credential_fields"] as? [[String: Any]] ?? []).compactMap(field)
            return ConnectorCatalogEntry(
                kind: kind,
                name: (row["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? kind,
                description: row["description"] as? String ?? "",
                authKind: row["auth_kind"] as? String ?? "",
                color: row["color"] as? String,
                phase: row["phase"] as? String ?? "",
                mcpMode: row["mcp_mode"] as? String,
                category: row["category"] as? String ?? "",
                guideURL: (row["guide_url"] as? String).flatMap { $0.isEmpty ? nil : $0 },
                authHint: (row["auth_hint"] as? String).flatMap { $0.isEmpty ? nil : $0 },
                oauthReady: row["oauth_ready"] as? Bool ?? false,
                credentialFields: fields)
        }
    }

    /// A catalog `credential_fields` row: `password` (or `secret`) is hidden, `tags` is a comma-separated list.
    private static func field(_ row: [String: Any]) -> ConnectorField? {
        guard let key = row["key"] as? String, !key.isEmpty else { return nil }
        let type = row["field_type"] as? String
        let kind: ConnectorField.Kind =
            row["secret"] as? Bool == true || type == "password" ? .secret
            : type == "url" ? .url
            : type == "tags" ? .tags
            : .text
        return ConnectorField(
            key: key, label: (row["label"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? key, kind: kind,
            required: row["required"] as? Bool ?? true,
            placeholder: (row["placeholder"] as? String).flatMap { $0.isEmpty ? nil : $0 },
            help: (row["help"] as? String).flatMap { $0.isEmpty ? nil : $0 })
    }

    /// Kinds that take a host CLI, a local process or a multi-step sign-in are set up on the web or desktop app.
    var setup: Setup {
        if kind.hasSuffix("-cli") || mcpMode == "stdio" { return .web }
        switch authKind {
        case "oauth2":
            return oauthReady ? .oauth : .web
        case "personal_token":
            return .form([ConnectorField(key: "token", label: L("connectors.field.token"), kind: .secret)])
        case "api_key":
            var fields = [ConnectorField(key: "api_key", label: L("connectors.field.apiKey"), kind: .secret)]
            if ["tencent-ima", "tencent-lexiang"].contains(kind) {
                fields.append(ConnectorField(key: "client_id", label: L("connectors.field.clientId"), required: false))
            }
            return .form(fields)
        case "imap_app_password":
            return .form([
                ConnectorField(key: "email", label: L("connectors.field.email"), kind: .email),
                ConnectorField(key: "password", label: L("connectors.field.password"), kind: .secret),
            ])
        case "custom_fields":
            return .form(credentialFields)
        default:
            return .web
        }
    }

    /// The Add list: available kinds not connected yet, grouped by category in catalog order.
    static func addable(_ catalog: [ConnectorCatalogEntry], connected: [ConnectorInstance]) -> [(String, [ConnectorCatalogEntry])] {
        let taken = Set(connected.map(\.kind))
        var order: [String] = []
        var groups: [String: [ConnectorCatalogEntry]] = [:]
        // Categories keep their catalog position even after their first kinds are connected.
        for entry in catalog where entry.phase == "available" {
            if !order.contains(entry.category) { order.append(entry.category) }
            if !taken.contains(entry.kind) { groups[entry.category, default: []].append(entry) }
        }
        return order.compactMap { category in groups[category].map { (category, $0) } }
    }
}

/// A connected account from `GET /api/connector-instances`.
nonisolated struct ConnectorInstance: Identifiable, Equatable {
    enum State: Equatable { case on, off, attention }
    var id: String
    var kind: String
    var displayName: String
    var status: String
    var defaultOpen: Bool

    var state: State {
        guard status == "active" else { return .attention }
        return defaultOpen ? .on : .off
    }

    /// Only the user's own connectors; custom MCP servers (`custom:…`) are managed on the web.
    static func parse(_ data: Any) -> [ConnectorInstance] {
        (data as? [[String: Any]] ?? []).compactMap { row in
            guard row["can_manage"] as? Bool == true, let id = row["instance_id"] as? String,
                  !id.isEmpty, !id.hasPrefix("custom:"), let kind = row["kind"] as? String else { return nil }
            return ConnectorInstance(
                id: id, kind: kind,
                displayName: (row["display_name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? kind,
                status: row["status"] as? String ?? "",
                defaultOpen: row["default_open"] as? Bool ?? false)
        }
    }
}

nonisolated enum ConnectorCredentials {
    /// Trimmed form values, empty ones left out; a `tags` field becomes a string array.
    static func build(_ fields: [ConnectorField], values: [String: String]) -> [String: Any] {
        var credentials: [String: Any] = [:]
        for field in fields {
            let value = (values[field.key] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            if field.kind == .tags {
                let tags = value.split(whereSeparator: { $0 == "," || $0 == "，" })
                    .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                    .filter { !$0.isEmpty }
                if !tags.isEmpty { credentials[field.key] = tags }
            } else if !value.isEmpty {
                credentials[field.key] = value
            }
        }
        return credentials
    }

    /// Every required field has a value.
    static func isComplete(_ fields: [ConnectorField], values: [String: String]) -> Bool {
        let filled = build(fields, values: values)
        return fields.allSatisfy { !$0.required || filled[$0.key] != nil }
    }

    /// OAuth tokens the server finished exchanging, as instance credentials.
    static func fromOAuth(_ tokens: [String: Any]) -> [String: Any] {
        let keys = ["access_token", "refresh_token", "expires_at", "oauth_client_id", "oauth_client_secret", "openid"]
        var credentials: [String: Any] = [:]
        for key in keys {
            guard let value = tokens[key], !(value is NSNull) else { continue }
            if let text = value as? String, text.isEmpty { continue }
            credentials[key] = value
        }
        return credentials
    }

    /// `GET /api/connectors/oauth/pending/{state_id}`: `status == "ok"` carries the tokens, anything else a message.
    static func outcome(_ body: [String: Any]) -> (ok: Bool, credentials: [String: Any], message: String?) {
        let status = body["status"] as? String ?? "ok"
        guard status == "ok" else { return (false, [:], body["message"] as? String) }
        return (true, fromOAuth(body["tokens"] as? [String: Any] ?? [:]), nil)
    }
}

extension ServerBackend {
    func connectorCatalog() async throws -> [ConnectorCatalogEntry] {
        ConnectorCatalogEntry.parse(try await json(.get, "/api/connectors/catalog"))
    }

    func connectorInstances() async throws -> [ConnectorInstance] {
        ConnectorInstance.parse(try await json(.get, "/api/connector-instances"))
    }

    /// New connectors are on in chats straight away.
    func addConnector(_ entry: ConnectorCatalogEntry, credentials: [String: Any]) async throws {
        _ = try await raw(.post, "/api/connector-instances", json: [
            "kind": entry.kind, "display_name": entry.name, "credentials": credentials, "default_open": true,
        ])
    }

    func reconnectConnector(_ id: String, credentials: [String: Any]) async throws {
        _ = try await raw(.patch, "/api/connector-instances/\(id)", json: ["credentials": credentials])
    }

    func setConnectorInChats(_ id: String, _ on: Bool) async throws {
        _ = try await raw(.patch, "/api/connector-instances/\(id)", json: ["default_open": on])
    }

    /// `nil` when it works, else the reason.
    func testConnector(_ id: String) async throws -> String? {
        let body = try await json(.post, "/api/connector-instances/\(id)/test", timeout: 90) as? [String: Any] ?? [:]
        if body["ok"] as? Bool == true { return nil }
        return (body["error"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? L("connectors.test.failed")
    }

    func removeConnector(_ id: String) async throws {
        _ = try await raw(.delete, "/api/connector-instances/\(id)")
    }

    /// The server's own Connectors page, for kinds the phone does not set up.
    var connectorsPage: URL { url("/connectors") }

    fileprivate func startConnectorOAuth(kind: String) async throws -> (authorize: URL, state: String) {
        let body = try await json(.post, "/api/connectors/oauth/start", json: ["target": ["type": "catalog", "kind": kind]]) as? [String: Any]
        guard let link = (body?["authorize_url"] as? String).flatMap(URL.init(string:)),
              let state = body?["state_id"] as? String else { throw APIError(kind: .server, status: 502, message: nil) }
        return (link, state)
    }

    /// `nil` until the browser has come back to the server (404).
    fileprivate func connectorOAuthResult(_ state: String) async throws -> [String: Any]? {
        do {
            return try await json(.get, "/api/connectors/oauth/pending/\(state)") as? [String: Any] ?? [:]
        } catch let error as APIError where error.status == 404 {
            return nil
        }
    }
}

/// Signs a connector in with OAuth: the provider's page in a browser sheet while the server's
/// pending result is polled. Closing the sheet or cancelling the task stops it.
final class ConnectorOAuth: NSObject, ASWebAuthenticationPresentationContextProviding {
    private var closed = false

    func credentials(_ server: ServerBackend, kind: String) async throws -> [String: Any] {
        let start = try await server.startConnectorOAuth(kind: kind)
        // No callback scheme: the server receives the redirect, and the sheet stays until closed.
        let web = ASWebAuthenticationSession(url: start.authorize, callbackURLScheme: nil) { @Sendable [weak self] _, _ in
            Task { @MainActor in self?.closed = true }
        }
        web.presentationContextProvider = self
        guard web.start() else { throw APIError(kind: .network, status: 0, message: nil) }
        defer { web.cancel() }
        let deadline = ContinuousClock.now + .seconds(300)
        while ContinuousClock.now < deadline {
            try await Task.sleep(for: .milliseconds(1500))
            // One more look after the sheet closes: the user may close it on the success page.
            let wasClosed = closed
            if let body = try await server.connectorOAuthResult(start.state) {
                let outcome = ConnectorCredentials.outcome(body)
                guard outcome.ok else { throw APIError(kind: .rejected, status: 400, message: outcome.message) }
                return outcome.credentials
            }
            if wasClosed { throw CancellationError() }
        }
        throw APIError(kind: .rejected, status: 408, message: L("connectors.oauth.timeout"))
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let scene = scenes.first { $0.activationState == .foregroundActive } ?? scenes.first
        return scene?.keyWindow ?? ASPresentationAnchor()
    }
}
