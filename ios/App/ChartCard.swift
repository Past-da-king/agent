import AgentProtocol
import Charts
import SwiftUI

struct ChartCard: View {
    struct Point: Identifiable {
        let id: Int
        let label, series: String
        let amount: Double
    }
    let kind: String
    let points: [Point]
    init(kind: String, arguments: [OpenValue]) {
        self.kind = kind
        var data = [Point]()
        if arguments.count >= 2 {
            let labels = arguments[0].items
            let series: [OpenValue] = kind == "PieChart" ? [.call("Series", [.text("Value"), arguments[1]])] : arguments[1].items
            for entry in series {
                guard case let .call("Series", args) = entry, args.count >= 2 else { continue }
                for (label, raw) in zip(labels, args[1].items) {
                    if let number = Double(raw.string), number.isFinite, kind != "PieChart" || number > 0 {
                        data.append(Point(id: data.count, label: label.string, series: args[0].string, amount: number))
                    }
                }
            }
        }
        points = data
    }
    var body: some View {
        if points.isEmpty { Text("No chart data").foregroundStyle(.secondary) }
        else {
            Chart(points) { point in
                if kind == "PieChart" {
                    SectorMark(angle: .value("Amount", point.amount), innerRadius: .ratio(0.55), angularInset: 1)
                        .foregroundStyle(by: .value("Category", point.label))
                } else if kind == "BarChart" {
                    BarMark(x: .value("Category", point.label), y: .value("Amount", point.amount))
                        .foregroundStyle(by: .value("Series", point.series))
                        .cornerRadius(6)
                        .position(by: .value("Series", point.series))
                } else {
                    LineMark(x: .value("Category", point.label), y: .value("Amount", point.amount))
                        .foregroundStyle(by: .value("Series", point.series))
                        .symbol(by: .value("Series", point.series))
                }
            }.chartForegroundStyleScale(range: [Color.accentColor, Color.teal, Color.pink, Color.cyan, Color.indigo]).frame(height: 208)
            DisclosureGroup("Values") {
                ForEach(points) { point in
                    LabeledContent(point.label + " · " + point.series, value: point.amount.formatted())
                }
            }
        }
    }
}
