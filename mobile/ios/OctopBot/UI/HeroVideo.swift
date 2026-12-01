import AVFoundation
import SwiftUI
import UIKit

/// The sign-in page's team, animated: a short silent clip (made from the launch art) played forward and back in
/// a loop. It has no sound track, so it never takes the audio session from music the user is playing.
struct HeroVideo: UIViewRepresentable {
    /// A bundled .mp4, without the extension.
    let name: String

    func makeUIView(context: Context) -> LoopingPlayerView {
        let view = LoopingPlayerView()
        view.play(Bundle.main.url(forResource: name, withExtension: "mp4"))
        return view
    }

    func updateUIView(_ view: LoopingPlayerView, context: Context) {
        view.play(Bundle.main.url(forResource: name, withExtension: "mp4"))
    }

    static func dismantleUIView(_ view: LoopingPlayerView, coordinator: ()) {
        view.stop()
    }
}

final class LoopingPlayerView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    private var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    private var player: AVQueuePlayer?
    private var looper: AVPlayerLooper?
    private var url: URL?
    private var resume: NSObjectProtocol?

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isUserInteractionEnabled = false
        playerLayer.videoGravity = .resizeAspect
        // Playback pauses in the background; carry on when the app is back.
        resume = NotificationCenter.default.addObserver(
            forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated { self?.player?.play() }
        }
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    func play(_ url: URL?) {
        guard url != self.url else { return }
        self.url = url
        stop()
        guard let url else { return }
        let player = AVQueuePlayer()
        player.isMuted = true
        player.preventsDisplaySleepDuringVideoPlayback = false
        looper = AVPlayerLooper(player: player, templateItem: AVPlayerItem(url: url))
        playerLayer.player = player
        self.player = player
        player.play()
    }

    func stop() {
        player?.pause()
        looper = nil
        player = nil
        playerLayer.player = nil
    }
}
