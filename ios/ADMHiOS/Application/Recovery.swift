import BackgroundTasks
import UIKit

final class Recovery: NSObject, UIApplicationDelegate {
    static let identifier = "com.locusable.admh.transcription"

    static let voice = "com.locusable.admh.voice-recovery"
    static let organization = "com.locusable.admh.organization"

    static let nightlyOrganization = "com.locusable.admh.organization.nightly"

    enum Stage: String, CaseIterable {
        case topics, cards, nightly
        func next(after now: Date) -> Date {
            switch self {
            case .topics: return now.addingTimeInterval(15 * 60)
            case .cards: return now.addingTimeInterval(30 * 60)
            case .nightly: return Calendar.current.nextDate(after: now, matching: DateComponents(hour: 23, minute: 30), matchingPolicy: .nextTime)!
            }
        }
        func deadline(at now: Date = .now) -> Date {
            let key = "memorySchedule." + rawValue
            if let saved = UserDefaults.standard.object(forKey: key) as? Date { return saved }
            let date = next(after: now)
            UserDefaults.standard.set(date, forKey: key)
            return date
        }
        func completed(at now: Date = .now) {
            UserDefaults.standard.set(next(after: now), forKey: "memorySchedule." + rawValue)
        }
    }

    static func nextOrganizationDate() -> Date {
        Stage.allCases.map { $0.deadline() }.min()!
    }

    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.identifier, using: .main) { task in
            Task { @MainActor in
                let capture = Capture.shared
                task.expirationHandler = {
                    Task { @MainActor in capture.interruptProcessing() }
                }
                let completed = await capture.recover()
                if !completed { Self.schedule() }
                task.setTaskCompleted(success: completed)
            }
        }
        BGTaskScheduler.shared.register(forTaskWithIdentifier:Self.voice,using:.main) { task in
            Task { @MainActor in
                task.expirationHandler = { Task { @MainActor in VoiceRecovery.interrupt() } }
                let done = await VoiceRecovery.recover()
                if !done { Self.scheduleVoiceRecovery() }
                task.setTaskCompleted(success:done)
            }
        }
        for identifier in [Self.organization, Self.nightlyOrganization] {
            BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: .main) { task in
                Task { @MainActor in
                    let queue = OrganizationQueue.shared
                    task.expirationHandler = { Task { @MainActor in queue.cancel() } }
                    defer { Self.scheduleOrganization() }
                    do {
                        try await queue.process()
                        task.setTaskCompleted(success: true)
                    } catch {
                        task.setTaskCompleted(success: false)
                    }
                }
            }
        }
        Self.scheduleOrganization()
        return true
    }

    static func scheduleOrganization() {
        guard (try? ModelSettings.saved.endpoint()) != nil else { return }
        for (id, date) in [(organization, min(Stage.topics.deadline(), Stage.cards.deadline())), (nightlyOrganization, Stage.nightly.deadline())] {
            let request = BGProcessingTaskRequest(identifier: id)
            request.requiresNetworkConnectivity = true
            request.earliestBeginDate = max(date, Date.now.addingTimeInterval(5))
            try? BGTaskScheduler.shared.submit(request)
        }
    }

    static func scheduleVoiceRecovery() {
        let request = BGProcessingTaskRequest(identifier:voice)
        request.earliestBeginDate = .now.addingTimeInterval(20)
        try? BGTaskScheduler.shared.submit(request)
    }

    static func schedule() {
        let request = BGProcessingTaskRequest(identifier: identifier)
        request.requiresExternalPower = false
        request.requiresNetworkConnectivity = false
        try? BGTaskScheduler.shared.submit(request)
    }
}
