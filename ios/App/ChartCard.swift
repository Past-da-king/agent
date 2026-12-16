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
    let palette: Palette
    let height: CGFloat
    let pie: Bool
    let xLabel, yLabel: String
    init(kind: String, arguments: [OpenValue], palette:Palette) {
        self.palette = palette
        func field(_ i:Int) -> String { arguments.indices.contains(i) ? arguments[i].string : "" }
        height = CGFloat(min(320,max(120,Double(field(5)) ?? 180)))
        pie = field(2) == "pie"
        xLabel = field(3)
        yLabel = field(4)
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
    private var colors: [Color] { [palette.accent, palette.colorForReview, .teal, palette.danger, .indigo] }

    var body: some View {
        if points.isEmpty { Text("No chart data").foregroundStyle(.secondary) }
        else {
            VStack(alignment:.leading,spacing:8) {
                if kind == "PieChart" { pieChart } else { seriesChart }
                DisclosureGroup("Values") {
                    ForEach(points) { point in
                        LabeledContent(point.label + " · " + point.series, value: point.amount.formatted())
                    }
                }.font(.footnote).padding(.top,4)
            }
        }
    }

    private var pieChart: some View {
        let total = points.reduce(0.0) { $0 + $1.amount }
        return HStack(spacing:18) {
            Chart(points) { point in
                SectorMark(angle:.value("Amount",point.amount), innerRadius:.ratio(pie ? 0 : 0.66), angularInset:pie ? 0 : 1)
                    .foregroundStyle(colors[point.id % colors.count])
            }.frame(width:132,height:132)
            VStack(alignment:.leading,spacing:6) {
                ForEach(points) { point in
                    HStack(spacing:8) {
                        Circle().fill(colors[point.id % colors.count]).frame(width:10,height:10)
                        Text(point.label + "  " + (point.amount / total).formatted(.percent.precision(.fractionLength(0))))
                    }.font(.subheadline)
                }
            }
        }
    }

    private var seriesChart: some View {
        Chart(points) { point in
            if kind == "BarChart" {
                BarMark(x:.value("Category",point.label), y:.value("Amount",point.amount))
                    .foregroundStyle(by:.value("Series",point.series))
                    .cornerRadius(6).position(by:.value("Series",point.series))
            } else {
                LineMark(x:.value("Category",point.label), y:.value("Amount",point.amount))
                    .foregroundStyle(by:.value("Series",point.series))
                    .lineStyle(StrokeStyle(lineWidth:3,lineCap:.round,lineJoin:.round))
                    .symbol(.circle).symbolSize(48)
            }
        }.chartForegroundStyleScale(range:colors)
            .chartYAxis {
                AxisMarks(position:.leading, values:.automatic(desiredCount:4)) { _ in
                    AxisGridLine().foregroundStyle(palette.line.opacity(0.5))
                    AxisValueLabel()
                }
            }
            .chartXAxisLabel(xLabel).chartYAxisLabel(yLabel)
            .chartLegend(position:.bottom,alignment:.leading,spacing:8)
            .frame(height:height)
    }
}
