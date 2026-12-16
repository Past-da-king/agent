import AgentProtocol
import SwiftUI
import UIKit
@preconcurrency import WebKit

@MainActor
final class AgentBrowser: NSObject, ObservableObject, WKNavigationDelegate, WKUIDelegate {
    @Published var isOpen = false
    @Published var presented = false
    @Published var urlString = ""
    @Published var pageTitle = ""
    @Published var loading = false
    @Published var canGoBack = false
    @Published var canGoForward = false
    @Published var desktopMode = false
    @Published var agentStatus: String?
    @Published var handoffReason: String?

    let webView: WKWebView
    private weak var offscreenContainer: UIView?
    private weak var visibleContainer: UIView?
    private var navigationWaiter: CheckedContinuation<Void, Never>?
    private var handoffWaiter: CheckedContinuation<String, Never>?

    static let toolManifest: [[String: Any]] = [
        [
            "name": "browser_open",
            "group": "browser",
            "description": "Open a URL in the iPhone's in-app browser.",
            "readOnly": false,
            "params": [
                "type": "object",
                "properties": [
                    "url": ["type": "string", "description": "Full https:// URL to open."],
                    "desktop": ["type": "boolean", "description": "Optional. Request desktop layout."]
                ],
                "required": ["url"]
            ]
        ],
        [
            "name": "browser_read",
            "group": "browser",
            "description": "Read the visible text, title and URL of the current page in the iPhone browser.",
            "readOnly": true,
            "params": [
                "type": "object",
                "properties": [
                    "maxChars": ["type": "integer", "description": "Optional max characters to return (default 12000)."]
                ]
            ]
        ],
        [
            "name": "browser_snapshot",
            "group": "browser",
            "description": "List interactive elements on the current iPhone browser page with refs (e1, e2, ...).",
            "readOnly": true,
            "params": ["type": "object", "properties": [String: Any]()]
        ],
        [
            "name": "browser_click",
            "group": "browser",
            "description": "Click an element on the current iPhone browser page by ref, CSS selector, or visible text.",
            "readOnly": false,
            "params": [
                "type": "object",
                "properties": [
                    "ref": ["type": "string", "description": "Element ref from browser_snapshot, e.g. e3."],
                    "selector": ["type": "string", "description": "CSS selector."],
                    "text": ["type": "string", "description": "Visible button or link text."]
                ]
            ]
        ],
        [
            "name": "browser_type",
            "group": "browser",
            "description": "Type text into an input or textarea on the current iPhone browser page.",
            "readOnly": false,
            "params": [
                "type": "object",
                "properties": [
                    "ref": ["type": "string", "description": "Element ref from browser_snapshot."],
                    "selector": ["type": "string", "description": "CSS selector."],
                    "text": ["type": "string", "description": "Text to enter."],
                    "clear": ["type": "boolean", "description": "Replace existing value (default true)."],
                    "submit": ["type": "boolean", "description": "Submit the form or press Enter after typing."]
                ],
                "required": ["text"]
            ]
        ],
        [
            "name": "browser_press_key",
            "group": "browser",
            "description": "Dispatch a key press (Enter, Tab, Escape, ArrowDown, ArrowUp, Backspace) in the iPhone browser.",
            "readOnly": false,
            "params": [
                "type": "object",
                "properties": [
                    "key": ["type": "string", "description": "Key name, e.g. Enter, Escape, Tab."]
                ],
                "required": ["key"]
            ]
        ],
        [
            "name": "browser_scroll",
            "group": "browser",
            "description": "Scroll the current page in the iPhone browser.",
            "readOnly": false,
            "params": [
                "type": "object",
                "properties": [
                    "direction": ["type": "string", "description": "down, up, top, or bottom."],
                    "dy": ["type": "integer", "description": "Optional pixel offset."]
                ]
            ]
        ],
        [
            "name": "browser_back",
            "group": "browser",
            "description": "Go back one page in the iPhone browser history.",
            "readOnly": false,
            "params": ["type": "object", "properties": [String: Any]()]
        ],
        [
            "name": "browser_wait_for",
            "group": "browser",
            "description": "Wait for text or a CSS selector to appear on the current iPhone browser page.",
            "readOnly": true,
            "params": [
                "type": "object",
                "properties": [
                    "text": ["type": "string", "description": "Text to wait for."],
                    "selector": ["type": "string", "description": "CSS selector to wait for."],
                    "timeoutMs": ["type": "integer", "description": "Max wait in milliseconds (default 10000)."]
                ]
            ]
        ],
        [
            "name": "browser_look",
            "group": "browser",
            "description": "Take a screenshot of the current iPhone browser page so the agent can see it.",
            "readOnly": true,
            "params": ["type": "object", "properties": [String: Any]()]
        ],
        [
            "name": "browser_handoff",
            "group": "browser",
            "description": "Show the iPhone browser to the user so they can sign in, solve a check, or tap Done.",
            "readOnly": false,
            "params": [
                "type": "object",
                "properties": [
                    "reason": ["type": "string", "description": "Short instruction for the user."]
                ]
            ]
        ],
        [
            "name": "browser_close",
            "group": "browser",
            "description": "Close the iPhone browser view and stop loading.",
            "readOnly": false,
            "params": ["type": "object", "properties": [String: Any]()]
        ]
    ]

    override init() {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.allowsInlineMediaPlayback = true
        config.defaultWebpagePreferences.allowsContentJavaScript = true
        let view = WKWebView(frame: CGRect(x: 0, y: 0, width: 393, height: 760), configuration: config)
        view.allowsBackForwardNavigationGestures = true
        view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        self.webView = view
        super.init()
        view.navigationDelegate = self
        view.uiDelegate = self
    }

    func mountOffscreen(in container: UIView) {
        offscreenContainer = container
        if visibleContainer == nil {
            attachWebView(to: container)
        }
    }

    func mountVisible(in container: UIView) {
        visibleContainer = container
        attachWebView(to: container)
    }

    func unmountVisible(_ container: UIView) {
        guard visibleContainer === container else { return }
        visibleContainer = nil
        if let offscreenContainer {
            attachWebView(to: offscreenContainer)
        }
    }

    private func attachWebView(to container: UIView) {
        if webView.superview !== container {
            webView.removeFromSuperview()
            webView.frame = container.bounds.isEmpty ? CGRect(x: 0, y: 0, width: 393, height: 760) : container.bounds
            container.addSubview(webView)
        } else if !container.bounds.isEmpty && webView.frame != container.bounds {
            webView.frame = container.bounds
        }
    }

    func openForUser(initialURL: String? = nil) {
        presented = true
        if let initialURL, !initialURL.isEmpty {
            loadURL(initialURL)
        } else if urlString.isEmpty {
            loadURL("https://www.google.com")
        }
    }

    func loadURL(_ raw: String) {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let normalized = trimmed.contains("://") ? trimmed : "https://" + trimmed
        guard let url = URL(string: normalized), let scheme = url.scheme?.lowercased(),
              scheme == "https" || scheme == "http" else { return }
        isOpen = true
        urlString = url.absoluteString
        updateUserAgent()
        webView.load(URLRequest(url: url))
    }

    func toggleDesktopMode() {
        desktopMode.toggle()
        updateUserAgent()
        if webView.url != nil { webView.reload() }
    }

    private func updateUserAgent() {
        webView.customUserAgent = desktopMode
            ? "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"
            : nil
    }

    func finishHandoff(status: String = "User completed handoff.") {
        handoffReason = nil
        if let waiter = handoffWaiter {
            handoffWaiter = nil
            waiter.resume(returning: status)
        }
    }

    func closeSheet() {
        presented = false
        reattachOffscreen()
        if handoffWaiter != nil {
            finishHandoff(status: "User closed the browser view.")
        }
    }

    func reattachOffscreen() {
        visibleContainer = nil
        if let offscreenContainer {
            attachWebView(to: offscreenContainer)
        }
    }

    func resetBrowser() {
        webView.stopLoading()
        webView.loadHTMLString("", baseURL: nil)
        isOpen = false
        presented = false
        urlString = ""
        pageTitle = ""
        agentStatus = nil
        finishHandoff(status: "Browser closed.")
    }

    func execute(tool: String, args: [String: Any], model: ChatModel) async throws -> Any {
        switch tool {
        case "browser_open":
            guard let raw = args["url"] as? String, !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                throw WireError.rejected("browser_open requires a url.")
            }
            if let desk = args["desktop"] as? Bool { desktopMode = desk }
            let normalized = raw.contains("://") ? raw : "https://" + raw
            guard let url = URL(string: normalized), let scheme = url.scheme?.lowercased(),
                  scheme == "https" || scheme == "http" else {
                throw WireError.rejected("Invalid URL: \(raw)")
            }
            isOpen = true
            presented = true
            agentStatus = "Opening \(url.host ?? url.absoluteString)…"
            defer { agentStatus = nil }
            updateUserAgent()
            webView.load(URLRequest(url: url))
            await waitForLoad(timeoutSeconds: 12)
            syncState()
            return ["ok": true, "url": urlString, "title": pageTitle]

        case "browser_read":
            let maxChars = max(500, min(50_000, (args["maxChars"] as? NSNumber)?.intValue ?? 12_000))
            agentStatus = "Reading page…"
            defer { agentStatus = nil }
            let js = """
            (() => {
              const text = (document.body ? document.body.innerText : '') || '';
              return JSON.stringify({
                url: location.href,
                title: document.title || '',
                text: text.slice(0, \(maxChars))
              });
            })()
            """
            let raw = try await evalString(js)
            if let data = raw.data(using: .utf8),
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                return obj
            }
            return ["url": urlString, "title": pageTitle, "text": raw]

        case "browser_snapshot":
            agentStatus = "Inspecting page…"
            defer { agentStatus = nil }
            let raw = try await evalString(Self.snapshotScript)
            if let data = raw.data(using: .utf8),
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                return obj
            }
            return ["url": urlString, "title": pageTitle, "elements": []]

        case "browser_click":
            let ref = args["ref"] as? String ?? ""
            let selector = args["selector"] as? String ?? ""
            let text = args["text"] as? String ?? ""
            agentStatus = "Clicking…"
            defer { agentStatus = nil }
            let payload = try jsonLiteral(["ref": ref, "selector": selector, "text": text])
            let raw = try await evalString(Self.clickScript(payload))
            try? await Task.sleep(for: .milliseconds(450))
            syncState()
            return parseJSONOrWrap(raw)

        case "browser_type":
            let ref = args["ref"] as? String ?? ""
            let selector = args["selector"] as? String ?? ""
            let text = args["text"] as? String ?? ""
            let clear = args["clear"] as? Bool ?? true
            let submit = args["submit"] as? Bool ?? false
            agentStatus = "Typing…"
            defer { agentStatus = nil }
            let payload = try jsonLiteral(["ref": ref, "selector": selector, "text": text, "clear": clear, "submit": submit])
            let raw = try await evalString(Self.typeScript(payload))
            if submit { try? await Task.sleep(for: .milliseconds(500)) }
            syncState()
            return parseJSONOrWrap(raw)

        case "browser_press_key":
            let key = args["key"] as? String ?? "Enter"
            agentStatus = "Pressing \(key)…"
            defer { agentStatus = nil }
            let payload = try jsonLiteral(["key": key])
            let raw = try await evalString(Self.keyScript(payload))
            try? await Task.sleep(for: .milliseconds(300))
            syncState()
            return parseJSONOrWrap(raw)

        case "browser_scroll":
            let direction = (args["direction"] as? String ?? "down").lowercased()
            let dy = (args["dy"] as? NSNumber)?.intValue
            let js: String
            if let dy {
                js = "window.scrollBy(0, \(dy)); JSON.stringify({ ok: true, scrollY: window.scrollY });"
            } else if direction == "top" {
                js = "window.scrollTo(0, 0); JSON.stringify({ ok: true, scrollY: window.scrollY });"
            } else if direction == "bottom" {
                js = "window.scrollTo(0, document.body.scrollHeight); JSON.stringify({ ok: true, scrollY: window.scrollY });"
            } else if direction == "up" {
                js = "window.scrollBy(0, -Math.round(window.innerHeight * 0.8)); JSON.stringify({ ok: true, scrollY: window.scrollY });"
            } else {
                js = "window.scrollBy(0, Math.round(window.innerHeight * 0.8)); JSON.stringify({ ok: true, scrollY: window.scrollY });"
            }
            let raw = try await evalString(js)
            return parseJSONOrWrap(raw)

        case "browser_back":
            if webView.canGoBack {
                webView.goBack()
                await waitForLoad(timeoutSeconds: 8)
            }
            syncState()
            return ["ok": true, "url": urlString, "title": pageTitle]

        case "browser_wait_for":
            let targetText = args["text"] as? String ?? ""
            let selector = args["selector"] as? String ?? ""
            let timeoutMs = max(500, min(30_000, (args["timeoutMs"] as? NSNumber)?.intValue ?? 10_000))
            agentStatus = "Waiting for page…"
            defer { agentStatus = nil }
            let deadline = Date().addingTimeInterval(Double(timeoutMs) / 1000.0)
            let payload = try jsonLiteral(["text": targetText, "selector": selector])
            while Date() < deadline {
                let raw = (try? await evalString(Self.waitCheckScript(payload))) ?? ""
                if raw == "true" {
                    syncState()
                    return ["ok": true, "matched": true, "url": urlString, "title": pageTitle]
                }
                try? await Task.sleep(for: .milliseconds(300))
            }
            syncState()
            return ["ok": false, "matched": false, "error": "Timed out waiting for match.", "url": urlString]

        case "browser_look":
            agentStatus = "Capturing screenshot…"
            defer { agentStatus = nil }
            let config = WKSnapshotConfiguration()
            config.snapshotWidth = NSNumber(value: 780)
            let image = try await webView.takeSnapshot(configuration: config)
            guard let jpeg = image.jpegData(compressionQuality: 0.78), !jpeg.isEmpty else {
                throw WireError.rejected("Could not capture browser screenshot.")
            }
            let uploadArgs = try ChatAttachment.upload(name: "iphone-browser.jpg", mime: "image/jpeg", bytes: jpeg)
            if let saved = try await model.request("files.savePasted", uploadArgs) as? [String: Any],
               let path = saved["path"] as? String, !path.isEmpty {
                return "Here is the iPhone browser page (\(pageTitle.isEmpty ? urlString : pageTitle)):\n[[image:\(path)]]\nURL: \(urlString)"
            }
            return ["ok": true, "url": urlString, "title": pageTitle, "bytes": jpeg.count]

        case "browser_handoff":
            let reason = (args["reason"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            handoffReason = (reason?.isEmpty == false) ? reason! : "Complete this step in the browser, then tap Done."
            isOpen = true
            presented = true
            let result = await withCheckedContinuation { continuation in
                handoffWaiter = continuation
            }
            syncState()
            return ["ok": true, "message": result, "url": urlString, "title": pageTitle]

        case "browser_close":
            resetBrowser()
            return ["ok": true]

        default:
            throw WireError.rejected("Unsupported browser tool: \(tool)")
        }
    }

    private func waitForLoad(timeoutSeconds: Double) async {
        if !webView.isLoading { return }
        await withCheckedContinuation { (continuation: CheckedContinuation<Void, Never>) in
            navigationWaiter = continuation
            Task { [weak self] in
                try? await Task.sleep(for: .seconds(timeoutSeconds))
                guard let self else { return }
                if let pending = self.navigationWaiter {
                    self.navigationWaiter = nil
                    pending.resume()
                }
            }
        }
    }

    private func completeNavigationWaiter() {
        syncState()
        if let pending = navigationWaiter {
            navigationWaiter = nil
            pending.resume()
        }
    }

    private func syncState() {
        loading = webView.isLoading
        canGoBack = webView.canGoBack
        canGoForward = webView.canGoForward
        if let current = webView.url?.absoluteString, !current.isEmpty, current != "about:blank" {
            urlString = current
        }
        if let title = webView.title, !title.isEmpty {
            pageTitle = title
        }
    }

    private func evalString(_ js: String) async throws -> String {
        let value = try await webView.evaluateJavaScript(js)
        if let s = value as? String { return s }
        if let b = value as? Bool { return b ? "true" : "false" }
        if let n = value as? NSNumber { return n.stringValue }
        return ""
    }

    private func jsonLiteral(_ dict: [String: Any]) throws -> String {
        let data = try JSONSerialization.data(withJSONObject: dict)
        return String(decoding: data, as: UTF8.self)
    }

    private func parseJSONOrWrap(_ raw: String) -> [String: Any] {
        if let data = raw.data(using: .utf8),
           let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
            return obj
        }
        return ["ok": true, "result": raw]
    }

    // MARK: - WKNavigationDelegate & WKUIDelegate

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        syncState()
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        completeNavigationWaiter()
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        completeNavigationWaiter()
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        completeNavigationWaiter()
    }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if navigationAction.targetFrame == nil {
            webView.load(navigationAction.request)
        }
        return nil
    }

    // MARK: - Embedded DOM scripts

    private static let snapshotScript = """
    (() => {
      const sel = 'a,button,input,textarea,select,[role="button"],[role="link"],[role="tab"],[contenteditable="true"]';
      const nodes = Array.from(document.querySelectorAll(sel));
      const out = [];
      let n = 0;
      for (const el of nodes) {
        const rect = el.getBoundingClientRect();
        if (rect.width < 2 || rect.height < 2) continue;
        const style = getComputedStyle(el);
        if (style.visibility === 'hidden' || style.display === 'none') continue;
        n += 1;
        const ref = 'e' + n;
        el.setAttribute('data-agent-ref', ref);
        const label = (el.getAttribute('aria-label') || el.innerText || el.value || el.placeholder || el.title || '').trim().replace(/\\s+/g, ' ').slice(0, 100);
        out.push({
          ref,
          tag: el.tagName.toLowerCase(),
          type: el.getAttribute('type') || '',
          label,
          href: el.getAttribute('href') || ''
        });
        if (out.length >= 120) break;
      }
      return JSON.stringify({ url: location.href, title: document.title || '', elements: out });
    })()
    """

    private static func clickScript(_ payload: String) -> String {
        """
        (() => {
          const p = \(payload);
          let el = null;
          if (p.ref) el = document.querySelector('[data-agent-ref="' + p.ref + '"]');
          if (!el && p.selector) el = document.querySelector(p.selector);
          if (!el && p.text) {
            const needle = p.text.toLowerCase();
            const candidates = Array.from(document.querySelectorAll('a,button,[role="button"],[role="link"],input[type="submit"]'));
            el = candidates.find(e => ((e.innerText || e.value || e.getAttribute('aria-label') || '').toLowerCase()).includes(needle));
          }
          if (!el) return JSON.stringify({ ok: false, error: 'Element not found' });
          el.scrollIntoView({ block: 'center', behavior: 'instant' });
          el.click();
          return JSON.stringify({ ok: true, tag: el.tagName.toLowerCase(), text: (el.innerText || '').trim().slice(0, 80) });
        })()
        """
    }

    private static func typeScript(_ payload: String) -> String {
        """
        (() => {
          const p = \(payload);
          let el = null;
          if (p.ref) el = document.querySelector('[data-agent-ref="' + p.ref + '"]');
          if (!el && p.selector) el = document.querySelector(p.selector);
          if (!el) el = document.activeElement;
          if (!el) return JSON.stringify({ ok: false, error: 'Input element not found' });
          el.focus();
          if (el.isContentEditable) {
            el.innerText = p.clear ? p.text : (el.innerText + p.text);
          } else {
            const proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
            const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
            const nextVal = p.clear ? p.text : ((el.value || '') + p.text);
            if (setter) setter.call(el, nextVal); else el.value = nextVal;
          }
          el.dispatchEvent(new Event('input', { bubbles: true }));
          el.dispatchEvent(new Event('change', { bubbles: true }));
          if (p.submit) {
            if (el.form) el.form.requestSubmit ? el.form.requestSubmit() : el.form.submit();
            else el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
          }
          return JSON.stringify({ ok: true });
        })()
        """
    }

    private static func keyScript(_ payload: String) -> String {
        """
        (() => {
          const p = \(payload);
          const target = document.activeElement || document.body;
          target.dispatchEvent(new KeyboardEvent('keydown', { key: p.key, bubbles: true }));
          target.dispatchEvent(new KeyboardEvent('keyup', { key: p.key, bubbles: true }));
          if (p.key === 'Enter' && target.form) {
            target.form.requestSubmit ? target.form.requestSubmit() : target.form.submit();
          }
          return JSON.stringify({ ok: true, key: p.key });
        })()
        """
    }

    private static func waitCheckScript(_ payload: String) -> String {
        """
        (() => {
          const p = \(payload);
          if (p.selector && document.querySelector(p.selector)) return 'true';
          if (p.text && ((document.body?.innerText || '').toLowerCase().includes(p.text.toLowerCase()))) return 'true';
          return 'false';
        })()
        """
    }
}

/// Invisible offscreen container so WKWebView has a live layout even when the sheet is closed.
struct AgentBrowserHost: UIViewRepresentable {
    @ObservedObject var browser: AgentBrowser

    func makeUIView(context: Context) -> UIView {
        let host = UIView(frame: CGRect(x: 0, y: 0, width: 393, height: 760))
        host.isUserInteractionEnabled = false
        host.alpha = 0.001
        browser.mountOffscreen(in: host)
        return host
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        browser.mountOffscreen(in: uiView)
    }
}

private struct BrowserWebViewSlot: UIViewRepresentable {
    @ObservedObject var browser: AgentBrowser

    func makeUIView(context: Context) -> UIView {
        let container = UIView()
        container.backgroundColor = .systemBackground
        browser.mountVisible(in: container)
        return container
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        browser.mountVisible(in: uiView)
    }
}

struct AgentBrowserSheet: View {
    @ObservedObject var browser: AgentBrowser
    let palette: Palette
    @State private var addressText = ""
    @FocusState private var editingURL: Bool

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if let reason = browser.handoffReason {
                    HStack(spacing: 12) {
                        Image(systemName: "hand.tap.fill").foregroundStyle(palette.colorForReview)
                        Text(reason).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
                        Button("Done") { browser.finishHandoff() }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.small)
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(palette.colorForReview.opacity(0.14))
                } else if let status = browser.agentStatus {
                    HStack(spacing: 8) {
                        ProgressView().controlSize(.small)
                        Text(status).font(.caption).foregroundStyle(palette.muted)
                        Spacer()
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 6)
                    .background(palette.surface)
                }

                HStack(spacing: 8) {
                    Image(systemName: browser.urlString.hasPrefix("https://") ? "lock.fill" : "globe")
                        .font(.caption)
                        .foregroundStyle(palette.muted)
                    TextField("Enter website URL", text: $addressText)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .submitLabel(.go)
                        .focused($editingURL)
                        .onSubmit {
                            editingURL = false
                            browser.loadURL(addressText)
                        }
                    if browser.loading {
                        Button { browser.webView.stopLoading() } label: {
                            Image(systemName: "xmark")
                        }
                        .accessibilityLabel("Stop loading")
                    } else {
                        Button { browser.webView.reload() } label: {
                            Image(systemName: "arrow.clockwise")
                        }
                        .accessibilityLabel("Reload page")
                    }
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(palette.surface, in: RoundedRectangle(cornerRadius: 12))
                .padding(.horizontal, 12)
                .padding(.vertical, 8)

                BrowserWebViewSlot(browser: browser)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)

                HStack(spacing: 24) {
                    Button { browser.webView.goBack() } label: {
                        Image(systemName: "chevron.backward").frame(width: 44, height: 40)
                    }.disabled(!browser.canGoBack).accessibilityLabel("Back")
                    Button { browser.webView.goForward() } label: {
                        Image(systemName: "chevron.forward").frame(width: 44, height: 40)
                    }.disabled(!browser.canGoForward).accessibilityLabel("Forward")
                    Spacer()
                    Button {
                        browser.toggleDesktopMode()
                    } label: {
                        Label(browser.desktopMode ? "Desktop" : "Mobile",
                              systemImage: browser.desktopMode ? "desktopcomputer" : "iphone")
                            .font(.caption.weight(.medium))
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
                .background(palette.surface)
            }
            .background(palette.canvas)
            .navigationTitle(browser.pageTitle.isEmpty ? "iPhone Browser" : browser.pageTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Close") { browser.closeSheet() }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if browser.handoffReason != nil {
                        Button("Done") { browser.finishHandoff() }.fontWeight(.semibold)
                    } else {
                        Button("Clear", role: .destructive) { browser.resetBrowser() }
                            .font(.subheadline)
                    }
                }
            }
            .onAppear { addressText = browser.urlString }
            .onDisappear { browser.reattachOffscreen() }
            .onChange(of: browser.urlString) { _, next in
                if !editingURL { addressText = next }
            }
        }
    }
}
