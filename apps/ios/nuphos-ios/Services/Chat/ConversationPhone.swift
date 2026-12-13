import Foundation

struct ConversationPhone: Decodable, Identifiable {
    let deviceId: String
    let label: String
    let enabled: Bool
    let state: String
    var id: String { deviceId }

    func displayName(in phones: [ConversationPhone]) -> String {
        guard phones.contains(where: { $0.label == label && $0.deviceId != deviceId }) else { return label }
        return "\(label) · \(deviceId.suffix(8))"
    }
}

extension AgentChatAPI {
    static func conversationPhones(
        token: String, teamId: String, sessionId: String, change: JSONValue? = nil
    ) async throws -> [ConversationPhone] {
        struct Response: Decodable { let phones: [ConversationPhone] }
        let data = try await send(
            change == nil ? "GET" : "PATCH", "agent/conversations/\(sessionId)/phone",
            query: [URLQueryItem(name: "teamId", value: teamId)], token: token,
            body: change.map { JSONValue.object(["deviceId": $0]) }, timeout: 12
        )
        return try JSONDecoder().decode(Response.self, from: data).phones
    }
}
