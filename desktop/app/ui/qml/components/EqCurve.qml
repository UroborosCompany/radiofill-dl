import QtQuick

// Плавная кривая АЧХ над ползунками. Полоса i стоит в центре i-й колонки (как ползунки под ней).
Canvas {
    id: root
    property var points: []          // дБ в точках freqs
    property var freqs: []
    property int bands: 10
    property real range: 12          // ±range дБ по высоте
    property real firstBand: 31
    property real lastBand: 16000
    property color lineColor: Theme.text
    property color zeroColor: Theme.text2
    property bool dimmed: false

    implicitHeight: 56
    renderStrategy: Canvas.Cooperative

    function xOf(f) {
        var col = width / bands
        var oct = Math.log(f / firstBand) / Math.log(lastBand / firstBand) * (bands - 1)
        return (oct + 0.5) * col
    }
    function yOf(db) {
        var pad = 4
        var c = height / 2
        return c - Math.max(-range, Math.min(range, db)) / range * (c - pad)
    }

    onPointsChanged: requestPaint()
    onWidthChanged: requestPaint()
    onHeightChanged: requestPaint()
    onLineColorChanged: requestPaint()
    onDimmedChanged: requestPaint()

    onPaint: {
        var ctx = getContext("2d")
        ctx.reset()
        ctx.clearRect(0, 0, width, height)
        // нулевая линия
        ctx.strokeStyle = zeroColor
        ctx.globalAlpha = 0.25
        ctx.lineWidth = 1
        ctx.beginPath()
        ctx.moveTo(0, Math.round(height / 2) + 0.5)
        ctx.lineTo(width, Math.round(height / 2) + 0.5)
        ctx.stroke()
        if (!points || points.length < 2 || points.length !== freqs.length) return

        var pts = []
        for (var i = 0; i < points.length; i++) {
            var x = xOf(freqs[i])
            if (x < -8 || x > width + 8) continue
            pts.push([x, yOf(points[i])])
        }
        if (pts.length < 2) return

        // заливка под кривой (до нуля)
        var zero = height / 2
        var grad = ctx.createLinearGradient(0, 0, 0, height)
        grad.addColorStop(0, Qt.rgba(lineColor.r, lineColor.g, lineColor.b, 0.16))
        grad.addColorStop(0.5, Qt.rgba(lineColor.r, lineColor.g, lineColor.b, 0.02))
        grad.addColorStop(1, Qt.rgba(lineColor.r, lineColor.g, lineColor.b, 0.16))
        ctx.globalAlpha = dimmed ? 0.4 : 1
        ctx.fillStyle = grad
        ctx.beginPath()
        ctx.moveTo(pts[0][0], zero)
        for (var j = 0; j < pts.length; j++) ctx.lineTo(pts[j][0], pts[j][1])
        ctx.lineTo(pts[pts.length - 1][0], zero)
        ctx.closePath()
        ctx.fill()

        // сама кривая
        ctx.strokeStyle = lineColor
        ctx.lineWidth = 2
        ctx.lineJoin = "round"
        ctx.beginPath()
        ctx.moveTo(pts[0][0], pts[0][1])
        for (var k = 1; k < pts.length; k++) ctx.lineTo(pts[k][0], pts[k][1])
        ctx.stroke()
    }
}
