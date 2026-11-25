import XCTest

final class NavigationTests: XCTestCase {
    @MainActor
    func testFirstLaunchStartsWithPermissionStep() {
        let app = XCUIApplication()
        app.launchArguments = ["-memorySetupComplete", "NO", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        XCTAssertTrue(app.navigationBars["权限"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["下一步"].exists)
        XCTAssertFalse(app.navigationBars["ADMH"].exists)
    }

    @MainActor
    func testOnboardingRequiresLocalModelsBeforeAI() throws {
        let app = XCUIApplication()
        app.launchArguments = ["-memorySetupComplete", "NO", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        let next = app.buttons["下一步"]
        XCTAssertTrue(next.waitForExistence(timeout: 10))
        try XCTSkipUnless(next.isEnabled, "需要已授权的测试模拟器")
        next.tap()
        if app.navigationBars["系统语音识别"].waitForExistence(timeout: 2) {
            if app.buttons["下载系统语音资源"].waitForExistence(timeout: 3) {
                XCTAssertFalse(app.buttons["下一步"].exists)
                return
            }
            if app.staticTexts["当前设备或语言暂不支持系统转写。"].exists { app.buttons["下一步"].tap() }
        }
        for title in ["向量模型", "声纹模型"] {
            XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5))
            let next = app.buttons["下一步"]
            if !next.isEnabled {
                XCTAssertTrue(app.buttons["下载模型"].exists)
                return
            }
            XCTAssertTrue(app.staticTexts["已下载"].exists)
            next.tap()
        }
        XCTAssertTrue(app.navigationBars["通用 AI 模型"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["验证并完成设置"].exists)
        XCTAssertFalse(app.buttons["完成设置"].exists)
        app.buttons["上一步"].tap()
        XCTAssertTrue(app.navigationBars["声纹模型"].exists)
    }

    @MainActor
    func testHomeAndDestinations() throws {
        let app = XCUIApplication()
        app.launchArguments = ["-memorySetupComplete", "YES", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        let shell = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let cancel = shell.alerts.buttons.containing(NSPredicate(format: "label IN %@", ["取消", "Cancel"])).firstMatch
        if cancel.exists { cancel.tap() }
        XCTAssertTrue(app.buttons["用户偏好"].waitForExistence(timeout: 15))
        XCTAssertTrue(app.switches.containing(NSPredicate(format: "label CONTAINS %@", "全天记忆")).firstMatch.exists)
        XCTAssertTrue(app.buttons["chat-composer-action"].exists)
        XCTAssertFalse(app.buttons["追加语音"].exists)
        let preferenceButton = app.buttons["用户偏好"].firstMatch
        let settingsButton = app.buttons["设置"].firstMatch
        XCTAssertEqual(preferenceButton.frame.midY, settingsButton.frame.midY, accuracy: 2)
        XCTAssertLessThan(preferenceButton.frame.midX, settingsButton.frame.midX)
        let homeScreenshot = XCTAttachment(screenshot: app.screenshot())
        homeScreenshot.name = "ADMH-首页"
        homeScreenshot.lifetime = .keepAlways
        add(homeScreenshot)

        let memoryEntries = app.buttons.matching(identifier: "记忆").allElementsBoundByIndex.filter { $0.isHittable }
        XCTAssertEqual(memoryEntries.count, 1)
        try XCTUnwrap(memoryEntries.first).tap()
        XCTAssertTrue(app.buttons["原文"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["原文"].isSelected)
        XCTAssertTrue(app.staticTexts["当天暂无原文"].exists || app.descendants(matching: .any)["transcript-row"].firstMatch.exists)
        let transcriptScreenshot = XCTAttachment(screenshot: app.screenshot())
        transcriptScreenshot.name = "记忆入口直接显示原文"
        transcriptScreenshot.lifetime = .keepAlways
        add(transcriptScreenshot)
        app.buttons["概览"].tap()
        let done = app.buttons["关闭"].firstMatch
        if done.exists { done.tap() }
        app.buttons["回忆"].firstMatch.tap()
        XCTAssertTrue(app.searchFields.firstMatch.waitForExistence(timeout: 5) || app.buttons["choose-memory-day"].exists)
        if done.exists { done.tap() }
        app.buttons["设置"].firstMatch.tap()
        let speaker = app.buttons["声纹"].firstMatch
        if !speaker.isHittable { app.swipeUp() }
        XCTAssertTrue(speaker.waitForExistence(timeout: 5))
        speaker.tap()
        XCTAssertTrue(app.navigationBars["说话人识别"].waitForExistence(timeout: 5))
    }
    @MainActor
    func testSystemCaptureAppShortcut() throws {
        let shortcuts = XCUIApplication(bundleIdentifier: "com.apple.shortcuts")
        shortcuts.launch()
        func tapIfPresent(_ label: String) {
            let button = shortcuts.buttons[label].firstMatch
            if button.exists && button.isHittable { button.tap() }
        }
        tapIfPresent("好")
        tapIfPresent("继续")
        tapIfPresent("继续")
        if !shortcuts.buttons["ADMH"].firstMatch.exists {
            if let back = shortcuts.navigationBars.buttons.allElementsBoundByIndex.first(where: { $0.isHittable && ($0.identifier.contains("Back") || $0.label.contains("快捷指令") || $0.label.contains("返回")) }) { back.tap() }
        }
        let folder = shortcuts.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS[c] %@", "ADMH")).firstMatch
        XCTAssertTrue(folder.waitForExistence(timeout: 5), shortcuts.debugDescription)
        guard folder.exists else { return }
        folder.tap()
        let action = shortcuts.buttons["mic"].firstMatch
        XCTAssertTrue(action.waitForExistence(timeout: 5), shortcuts.debugDescription)
        guard action.exists else { return }
        for _ in 0..<2 {
            action.tap()
            RunLoop.current.run(until: Date().addingTimeInterval(7))
            XCTAssertEqual(shortcuts.state, .runningForeground)
            tapIfPresent("完成")
        }
    }

}
