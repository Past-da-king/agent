import Foundation
import Testing
@testable import AgentProtocol

struct AuthenticatorTests {
    // RFC 6238 Appendix B. Seeds are ASCII "1234567890" repeated to the hash's block length.
    @Test func totpMatchesRFC6238Vectors() {
        let sha1 = Data("12345678901234567890".utf8)
        let sha256 = Data("12345678901234567890123456789012".utf8)
        let sha512 = Data("1234567890123456789012345678901234567890123456789012345678901234".utf8)
        let vectors: [(TimeInterval, String, String, String)] = [
            (59, "94287082", "46119246", "90693936"),
            (1_111_111_109, "07081804", "68084774", "25091201"),
            (1_111_111_111, "14050471", "67062674", "99943326"),
            (1_234_567_890, "89005924", "91819424", "93441116"),
            (2_000_000_000, "69279037", "90698825", "38618901"),
            (20_000_000_000, "65353130", "77737706", "47863826"),
        ]
        for (seconds, one, two, five) in vectors {
            let time = Date(timeIntervalSince1970: seconds)
            #expect(TOTP.code(secret: sha1, time: time, algorithm: .sha1, digits: 8) == one)
            #expect(TOTP.code(secret: sha256, time: time, algorithm: .sha256, digits: 8) == two)
            #expect(TOTP.code(secret: sha512, time: time, algorithm: .sha512, digits: 8) == five)
        }
        #expect(TOTP.code(secret: sha1, time: Date(timeIntervalSince1970: 59)) == "287082")
        #expect(TOTP.remaining(at: Date(timeIntervalSince1970: 59), period: 30) == 1)
        #expect(TOTP.remaining(at: Date(timeIntervalSince1970: 60), period: 30) == 30)
    }

    @Test func base32RoundTripsAndForgivesTyping() {
        let seed = Data("12345678901234567890".utf8)
        #expect(Base32.encode(seed) == "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        #expect(Base32.decode("gezd gnbv-gy3t qojq gezd gnbv gy3t qojq") == seed)
        #expect(Base32.decode("JBSWY3DPEHPK3PXP====") == Data([0x48, 0x65, 0x6C, 0x6C, 0x6F, 0x21, 0xDE, 0xAD, 0xBE, 0xEF]))
        #expect(Base32.decode("JBSWY3DP1") == nil)
        #expect(Base32.decode("") == nil)
    }

    @Test func parsesOtpauthLinks() throws {
        let link = "otpauth://totp/ACME%20Co:john.doe@example.com?secret=JBSWY3DPEHPK3PXP&issuer=ACME%20Co&algorithm=SHA256&digits=8&period=60"
        let result = try OTPAuthLink.parse(link)
        #expect(result.accounts.count == 1)
        let account = try #require(result.accounts.first)
        #expect(account.issuer == "ACME Co")
        #expect(account.account == "john.doe@example.com")
        #expect(account.algorithm == .sha256)
        #expect(account.digits == 8)
        #expect(account.period == 60)
        #expect(Base32.encode(account.secret) == "JBSWY3DPEHPK3PXP")

        let bare = try OTPAuthLink.parse("otpauth://totp/GitHub:demo?secret=jbswy3dpehpk3pxp").accounts[0]
        #expect(bare.issuer == "GitHub" && bare.account == "demo")
        #expect(bare.algorithm == .sha1 && bare.digits == 6 && bare.period == 30)
        #expect(bare.code(at: Date(timeIntervalSince1970: 59)) == "996554")

        let spaced = try OTPAuthLink.parse("otpauth://totp/My Bank:me?secret=JBSWY3DPEHPK3PXP").accounts[0]
        #expect(spaced.issuer == "My Bank")
    }

    @Test func rejectsWrongQRCodesWithAReason() {
        func reason(_ text: String) -> OTPImportError? {
            do { _ = try OTPAuthLink.parse(text); return nil } catch { return error as? OTPImportError }
        }
        #expect(reason("https://example.com") == .notAuthenticator)
        #expect(reason("agent://pair?v=1") == .notAuthenticator)
        #expect(reason("otpauth://hotp/x?secret=JBSWY3DPEHPK3PXP&counter=1") == .counterBased)
        #expect(reason("otpauth://totp/x?issuer=x") == .missingSecret)
        #expect(reason("otpauth://totp/x?secret=not!base32") == .invalidSecret)
        #expect(reason("otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&algorithm=MD5") == .unsupportedAlgorithm)
        #expect(reason("otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&digits=4") == .unsupportedDigits)
        #expect(reason("otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&period=0") == .unsupportedPeriod)
        #expect(reason("otpauth-migration://offline?data=!!!!") == .damagedExport)
        #expect(OTPAuthLink.looksLikeLink(" OTPAUTH://totp/x") && !OTPAuthLink.looksLikeLink("https://x"))
    }

    @Test func uriRoundTripsThroughTheParser() throws {
        let original = OTPAccount(issuer: "Strat Edge & Co", account: "ops@impetix.co.za",
                                  secret: Data("12345678901234567890".utf8), algorithm: .sha512, digits: 7, period: 45)
        let parsed = try OTPAuthLink.parse(original.uri).accounts[0]
        #expect(parsed.issuer == original.issuer)
        #expect(parsed.account == original.account)
        #expect(parsed.secret == original.secret)
        #expect(parsed.algorithm == .sha512 && parsed.digits == 7 && parsed.period == 45)
        #expect(parsed.matchKey == OTPAccount.matchKey(issuer: " strat edge & co", account: "OPS@impetix.co.za "))
    }

    // Built with protobuf field numbers from Google Authenticator's MigrationPayload: a GitHub
    // SHA-1/6 entry, a Strat Edge SHA-256/8 entry, and one HOTP entry that must be skipped.
    private let export = "CjUKCkhlbGxvId6tvu8SF0dpdEh1YjpkZW1vQGV4YW1wbGUuY29tGgZHaXRIdWIgASgBMAI4AApJCiAxMjM0NTY3ODkwMTIzNDU2Nzg5MDEyMzQ1Njc4OTAxMhIRb3BzQGltcGV0aXguY28uemEaClN0cmF0IEVkZ2UgAigCMAI4AAoiCgphYmNkZWZnaGlqEgdjb3VudGVyGgNPbGQgASgBMAE4ABABGAEgACi5YA%3D%3D"

    @Test func decodesGoogleAuthenticatorExports() throws {
        let result = try OTPAuthLink.parse("otpauth-migration://offline?data=" + export)
        #expect(result.accounts.count == 2)
        #expect(result.skipped == 1)
        #expect(result.batch == 0 && result.batches == 1)
        let github = result.accounts[0]
        #expect(github.issuer == "GitHub" && github.account == "demo@example.com")
        #expect(github.secret == Data([0x48, 0x65, 0x6C, 0x6C, 0x6F, 0x21, 0xDE, 0xAD, 0xBE, 0xEF]))
        #expect(github.algorithm == .sha1 && github.digits == 6 && github.period == 30)
        let strat = result.accounts[1]
        #expect(strat.issuer == "Strat Edge" && strat.account == "ops@impetix.co.za")
        #expect(strat.algorithm == .sha256 && strat.digits == 8)
        #expect(strat.code(at: Date(timeIntervalSince1970: 59)) == "46119246")

        let urlSafe = export.removingPercentEncoding!.replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        #expect(try OTPAuthLink.parse("otpauth-migration://offline?data=" + urlSafe).accounts.count == 2)
        #expect(throws: OTPImportError.damagedExport) {
            try MigrationPayload.decode(Data([0x0A, 0x40, 0x01]))
        }
    }

    @Test func rollingVaultCodesAdvanceThenExpire() {
        let start = Date(timeIntervalSince1970: 1_000)
        let rolling = RollingCode(code: "123456", next: "654321", received: start, remaining: 10, period: 30)
        #expect(rolling.value(at: start.addingTimeInterval(9))?.code == "123456")
        #expect(rolling.value(at: start.addingTimeInterval(10))?.code == "654321")
        #expect(rolling.value(at: start.addingTimeInterval(10))?.ends == start.addingTimeInterval(40))
        #expect(rolling.value(at: start.addingTimeInterval(40))?.code == nil)
        #expect(rolling.refreshAt == start.addingTimeInterval(11))
        let locked = RollingCode(code: "", next: "", received: start, remaining: 10, period: 30)
        #expect(locked.value(at: start)?.code == nil)
    }
}
