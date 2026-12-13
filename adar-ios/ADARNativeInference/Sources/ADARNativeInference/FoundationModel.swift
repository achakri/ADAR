import Foundation
#if canImport(FoundationModels)
import FoundationModels
#endif

/// Apple's on-device model. Each request gets a fresh session, so nothing carries over between them.
public struct ADARFoundationModel: Sendable {
    public init() {}

    public var isAvailable: Bool {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *) {
            return SystemLanguageModel.default.isAvailable
        }
        #endif
        return false
    }

    /// Takes the runtime's request JSON and returns a proposal as JSON.
    public func generate(requestJson: String) async throws -> String {
        let request = try ModelRequest(json: requestJson)
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *), isAvailable {
            return try await respond(to: request)
        }
        #endif
        throw ADARModelError.unavailable
    }

    #if canImport(FoundationModels)
    /// Two short turns work far better on a small model than one schema covering every action:
    /// first choose an action or none, then fill in its parameters.
    @available(iOS 26.0, macOS 26.0, *)
    private func respond(to request: ModelRequest) async throws -> String {
        // Without a loop there is one action per intent: after a result there is nothing left to choose.
        if (request.step > 0 && !request.loop) || request.actions.isEmpty { return ModelRequest.proposal(nil, body: "{}") }
        let session = LanguageModelSession(instructions: request.instructions)
        let options = GenerationOptions(sampling: .greedy, maximumResponseTokens: request.maxOutputTokens)
        do {
            let chosen = try await session.respond(
                to: request.choicePrompt,
                schema: try SchemaBuilder().choice(request.choices),
                options: options
            ).content.value(String.self, forProperty: "action")
            guard let action = request.actions.first(where: { $0.id == chosen }) else {
                return ModelRequest.proposal(nil, body: "{}")
            }
            if case .object(let fields) = action.body, fields.isEmpty {
                return ModelRequest.proposal(action, body: "{}")
            }
            let arguments = try await session.respond(
                to: request.argumentPrompt(for: action),
                schema: try SchemaBuilder().parameters(action.body),
                options: options
            )
            return ModelRequest.proposal(action, body: arguments.content.jsonString)
        } catch let error as LanguageModelSession.GenerationError {
            switch error {
            case .refusal: throw ADARModelError.refused
            case .guardrailViolation: throw ADARModelError.guardrail
            case .exceededContextWindowSize: throw ADARModelError.contextTooLarge
            case .unsupportedLanguageOrLocale: throw ADARModelError.unsupportedLanguage
            case .assetsUnavailable: throw ADARModelError.unavailable
            default: throw ADARModelError.generationFailed
            }
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw ADARModelError.generationFailed
        }
    }
    #endif
}

#if canImport(FoundationModels)
@available(iOS 26.0, macOS 26.0, *)
struct SchemaBuilder {
    /// Guided-generation type names must be unique within one schema.
    private final class Names {
        private var next = 0
        func make() -> String {
            next += 1
            return "T\(next)"
        }
    }

    private let names = Names()

    func choice(_ values: [String]) throws -> GenerationSchema {
        let action = DynamicGenerationSchema(name: names.make(), anyOf: values)
        return try GenerationSchema(root: object([("action", action, false)]), dependencies: [])
    }

    func parameters(_ shape: Shape) throws -> GenerationSchema {
        try GenerationSchema(root: schema(shape), dependencies: [])
    }

    private func object(_ fields: [(String, DynamicGenerationSchema, Bool)]) -> DynamicGenerationSchema {
        DynamicGenerationSchema(
            name: names.make(),
            properties: fields.map { DynamicGenerationSchema.Property(name: $0.0, schema: $0.1, isOptional: $0.2) }
        )
    }

    private func schema(_ shape: Shape) -> DynamicGenerationSchema {
        switch shape {
        case .object(let fields): object(fields.map { ($0.name, schema($0.shape), $0.optional) })
        case .array(let item): DynamicGenerationSchema(arrayOf: schema(item))
        case .string: DynamicGenerationSchema(type: String.self)
        case .choice(let values): DynamicGenerationSchema(name: names.make(), anyOf: values)
        case .integer: DynamicGenerationSchema(type: Int.self)
        case .number: DynamicGenerationSchema(type: Double.self)
        case .boolean: DynamicGenerationSchema(type: Bool.self)
        }
    }
}
#endif
