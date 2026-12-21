import QtQuick

Icon {
    id: sp
    name: "loader"
    size: 22
    color: Theme.text2
    property bool running: visible
    RotationAnimator on rotation {
        from: 0; to: 360; duration: 900
        loops: Animation.Infinite
        running: sp.running
    }
}
