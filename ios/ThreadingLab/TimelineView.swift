import UIKit

/// Draws work items as bars on a shared time axis (one or more groups, e.g. serial vs parallel).
final class TimelineView: UIView {

    private var groups: [LabResult] = []
    private let rowH: CGFloat = 30
    private let labelW: CGFloat = 150
    private var height: NSLayoutConstraint!
    private let colors: [UIColor] = [.systemGreen, .systemBlue, .systemOrange, .systemPurple, .systemTeal, .systemRed, .systemBrown]

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        contentMode = .redraw
        height = heightAnchor.constraint(equalToConstant: 10)
        height.isActive = true
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("Not used") }

    func show(_ results: LabResult...) {
        groups = results
        height.constant = CGFloat(results.reduce(0) { $0 + $1.chunks.count + 1 }) * rowH + 20
        setNeedsDisplay()
    }

    override func draw(_ rect: CGRect) {
        guard !groups.isEmpty else { return }
        let maxMs = max(groups.map { g in max(g.totalMs, g.chunks.map(\.endMs).max() ?? 1) }.max() ?? 1, 1)
        let chartW = bounds.width - labelW - 6
        let bold: [NSAttributedString.Key: Any] = [.font: UIFont.boldSystemFont(ofSize: 12), .foregroundColor: UIColor.label]
        let label: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 10), .foregroundColor: UIColor.label]
        let small: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 8), .foregroundColor: UIColor.secondaryLabel]
        var y: CGFloat = 0
        for g in groups {
            ("\(g.title): \(g.totalMs) ms" as NSString).draw(at: CGPoint(x: 2, y: y + 8), withAttributes: bold)
            y += rowH
            for (i, c) in g.chunks.enumerated() {
                ("\(c.id) \(c.label.prefix(20))" as NSString).draw(at: CGPoint(x: 2, y: y + 2), withAttributes: label)
                (String(c.thread.prefix(32)) as NSString).draw(at: CGPoint(x: 2, y: y + 16), withAttributes: small)
                let l = labelW + chartW * CGFloat(c.startMs) / CGFloat(maxMs)
                let r = labelW + chartW * CGFloat(max(c.endMs, c.startMs + 1)) / CGFloat(maxMs)
                colors[i % colors.count].setFill()
                UIBezierPath(roundedRect: CGRect(x: l, y: y + 4, width: max(r - l, 4), height: rowH - 10), cornerRadius: 4).fill()
                y += rowH
            }
        }
        ("0" as NSString).draw(at: CGPoint(x: labelW, y: bounds.height - 12), withAttributes: small)
        ("\(maxMs) ms" as NSString).draw(at: CGPoint(x: bounds.width - 46, y: bounds.height - 12), withAttributes: small)
    }
}
