import XCTest

@MainActor
final class NativeAppearanceTests: XCTestCase {
    private var app = XCUIApplication()
    private func launch(setup: Bool = false) {
        app.launchArguments = ["-memorySetupComplete", setup ? "NO" : "YES", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
    }
    private func capture(_ title: String) {
        // Native navigation and popover transitions can continue after a tap returns.
        RunLoop.current.run(until: Date().addingTimeInterval(0.65))
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = title
        shot.lifetime = .keepAlways
        add(shot)
    }
    private func tap(_ label: String) throws {
        let matches = app.buttons.matching(identifier: label)
        XCTAssertTrue(matches.firstMatch.waitForExistence(timeout: 5), label)
        if !matches.allElementsBoundByIndex.contains(where: { $0.isHittable }) { app.swipeUp() }
        try XCTUnwrap(matches.allElementsBoundByIndex.first(where: { $0.isHittable }), label).tap()
    }
    private func back() {
        let bar = app.navigationBars.allElementsBoundByIndex.last(where: { $0.isHittable })
        let button = bar?.buttons.allElementsBoundByIndex.first(where: { $0.isHittable })
        if let button {
            button.tap()
        } else {
            let edge = app.coordinate(withNormalizedOffset: CGVector(dx: 0.005, dy: 0.5))
            edge.press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.5)))
        }
    }
    func testReturnToLatestTopicFromEmptyDay() throws {
        launch()
        let date = app.buttons["choose-memory-day"]
        if !date.firstMatch.isHittable { try tap("记忆") }
        try tap("概览")
        try XCTSkipIf(app.staticTexts["当天暂无主题"].exists, "需要当天有主题的测试数据")
        let newest = date.label
        let jump = app.buttons["latest-collection-day"]
        for _ in 0..<7 {
            try tap("前一天")
            if jump.isHittable { break }
        }
        XCTAssertTrue(jump.isHittable)
        capture("空白日期与最近记录")
        jump.tap()
        XCTAssertEqual(date.label, newest)
        XCTAssertFalse(app.staticTexts["当天暂无主题"].exists)
    }

    func testDaySelectionInBothCollections() throws {
        launch()
        for page in ["记忆", "回忆"] {
            try tap(page)
            let date = app.buttons["choose-memory-day"]
            XCTAssertTrue(date.waitForExistence(timeout: 5))
            let today = date.label
            XCTAssertFalse(app.buttons["后一天"].isEnabled)
            try tap("前一天")
            XCTAssertNotEqual(date.label, today)
            capture(page + "日期栏")
            date.tap()
            XCTAssertTrue(app.datePickers.firstMatch.exists || app.buttons["回到今天"].exists)
            capture(page + "月历")
            try tap("回到今天")
            XCTAssertEqual(date.label, today)
            XCTAssertFalse(app.buttons["后一天"].isEnabled)
            try tap("关闭")
        }
    }

    func testManageWords() throws {
        launch()
        try tap("设置")
        try tap("词汇（Beta）")
        let term = "Test" + String(UUID().uuidString.prefix(5))
        let revised = term + "Plus"
        for (page, add) in [("自定义词汇", "添加自定义词"), ("高亮词汇", "添加高亮词")] {
            try tap(page)
            try tap(add)
            let field = app.textFields["输入词语"]
            field.tap()
            field.typeText(term)
            if page == "高亮词汇" {
                field.typeText("\n")
                try tap("蓝色")
                capture("高亮颜色预览")
            }
            try tap("保存")
            try tap(add)
            field.tap()
            field.typeText(term)
            try tap("保存")
            XCTAssertTrue(app.staticTexts["这个词已经在列表里了。"].waitForExistence(timeout: 3))
            try tap("取消")
            try tap("word-" + term)
            field.tap()
            field.typeText("Plus")
            try tap("保存")
            XCTAssertFalse(app.buttons["word-" + term].exists)
            try tap("word-" + revised)
            try tap("删除词条")
            try tap("删除")
            XCTAssertFalse(app.buttons["word-" + revised].waitForExistence(timeout: 1))
            back()
        }
    }

    func testFixedFilterAndUsagePeriods() throws {
        launch()
        try tap("设置")
        let filter = app.switches["短句屏蔽"]
        if !filter.isHittable { app.swipeUp() }
        XCTAssertTrue(filter.exists)
        XCTAssertFalse(filter.isEnabled)
        XCTAssertEqual(filter.value as? String, "1")
        try tap("Token 用量")
        XCTAssertTrue(app.buttons["日"].isSelected)
        XCTAssertFalse(app.buttons["下一期"].isEnabled)
        try tap("月")
        let range = app.staticTexts["usage-range"]
        let current = range.label
        try tap("上一期")
        XCTAssertNotEqual(range.label, current)
        try tap("下一期")
        XCTAssertEqual(range.label, current)
        XCTAssertFalse(app.buttons["下一期"].isEnabled)
        try tap("周")
        capture("Token 周统计")
        try tap("全部")
        XCTAssertFalse(app.buttons["上一期"].exists)
    }

    func testAboutAndThirdPartyLibraries() throws {
        launch()
        try tap("设置")
        try tap("关于")
        XCTAssertTrue(app.staticTexts["构建号"].exists)
        capture("关于 ADMH")
        try tap("about-libraries")
        for library in ["GRDB.swift", "EventSource", "sherpa-onnx", "ONNX Runtime", "SentencePiece"] {
            XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", library)).firstMatch.exists)
        }
    }

    func testSettingsInBothLanguages() throws {
        for (language, locale, settings, appearance, system) in [
            ("en", "en_US", "Settings", "Appearance", "System"),
            ("zh-Hans", "zh_CN", "设置", "外观", "跟随系统")
        ] {
            app.launchArguments = ["-memorySetupComplete", "YES", "-AppleLanguages", "(\(language))", "-AppleLocale", locale]
            app.launch()
            try tap(settings)
            let row = app.buttons[appearance].firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 5))
            XCTAssertEqual(row.value as? String, system)
            capture("Settings-" + language)
            row.tap()
            XCTAssertTrue(app.navigationBars[appearance].waitForExistence(timeout: 5))
            capture("Appearance-" + language)

            app.terminate()
        }
    }

    func testWorkspaceRetainsDayAndDraft() throws {
        app.launchArguments = ["-memorySetupComplete", "YES", "-conversationComposerDraft", "周六的安排", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        func visibleDay() throws -> XCUIElement {
            try XCTUnwrap(app.buttons.matching(identifier: "choose-memory-day").allElementsBoundByIndex.first(where: { $0.isHittable }))
        }
        let input = app.descendants(matching: .any)["chat-input"].firstMatch
        XCTAssertTrue(input.isHittable)
        try tap("记忆")
        XCTAssertFalse(input.isHittable)
        try tap("前一天")
        let yesterday = try visibleDay().label
        try tap("关闭")
        try tap("回忆")
        XCTAssertNotEqual(try visibleDay().label, yesterday)
        try tap("关闭")
        try tap("记忆")
        XCTAssertEqual(try visibleDay().label, yesterday)
        capture("独立阅读")
        try tap("关闭")
        XCTAssertEqual(input.value as? String, "周六的安排")
        try tap("设置")
        try tap("外观")
        XCTAssertTrue(app.navigationBars["外观"].waitForExistence(timeout: 5))
        capture("设置外观")
    }

    func testSettingsAndPreference() throws {
        launch()
        try tap("用户偏好")
        capture("用户偏好")
        try tap("取消")
        try tap("设置")
        capture("设置")
        for section in ["外观", "词汇（Beta）", "声纹", "模型", "Token 用量", "权限", "关于"] {
            try tap(section)
            capture(section)
            if section == "声纹", app.buttons["注册声纹"].exists {
                try tap("注册声纹")
                XCTAssertTrue(app.buttons["开始录音"].waitForExistence(timeout: 4))
                capture("声纹录制引导")
                try tap("取消")
            }
            let children = section == "模型" ? ["通用 AI 模型", "声纹模型", "向量模型"] : section == "词汇（Beta）" ? ["自定义词汇","高亮词汇"] : []
            for child in children {
                try tap(child)
                capture(child)
                back()
            }
            back()
        }
    }
    func testFirstLaunchPresentation() throws {
        launch(setup: true)
        XCTAssertTrue(app.navigationBars["权限"].waitForExistence(timeout: 6))
        capture("引导-权限")
        guard app.buttons["下一步"].isEnabled else { return }
        try tap("下一步")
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
        capture("引导-通用 AI 模型")
    }
    func testCollectionsAndActions() throws {
        launch()
        XCTAssertTrue(app.buttons["设置"].waitForExistence(timeout: 5))
        capture("首页")
        try tap("记忆")
        try tap("概览")
        capture("记忆概览")
        let topic = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "周末行程")).firstMatch
        if topic.exists {
            topic.tap()
            XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "周六下午去杭州")).firstMatch.waitForExistence(timeout: 4))
            capture("主题详情")
            back()
        }
        try tap("原文")
        capture("原文")
        if app.buttons["关闭"].exists { try tap("关闭") }
        try tap("回忆")
        capture("回忆")
        XCTAssertFalse(app.buttons["已归档"].exists)
        XCTAssertFalse(app.buttons["未归档"].exists)
        let card = app.descendants(matching: .any).matching(identifier: "recall-card").firstMatch
        if card.exists {
            XCTAssertFalse(app.buttons["recall-card"].exists)
            card.tap()
            XCTAssertTrue(card.isHittable)
            XCTAssertTrue(app.buttons["choose-memory-day"].firstMatch.isHittable)
            XCTAssertFalse(app.buttons["删除回忆"].exists)
            XCTAssertFalse(app.switches["定时提醒"].exists)
        }
        XCTAssertFalse(app.buttons["回忆操作"].exists)
    }
    func testPreparedReviewAndApprovalPages() throws {
        launch()
        try XCTSkipUnless(app.buttons["确认执行"].waitForExistence(timeout: 2), "需要专用确认与全天总结样本")
        capture("多项变更确认")
        try tap("取消")
        try tap("记忆")
        try tap("前一天")
        try tap("概览")
        let review = app.buttons.containing(NSPredicate(format: "label CONTAINS %@", "验收行程")).firstMatch
        XCTAssertTrue(review.waitForExistence(timeout: 5))
        review.tap()
        capture("全天总结")
        try tap("核对出发时间")
        capture("要点相关原文")
        back()
        XCTAssertTrue(app.buttons["核对出发时间"].waitForExistence(timeout: 5))
        back()
        XCTAssertTrue(app.buttons["choose-memory-day"].firstMatch.waitForExistence(timeout: 5))
    }

    func testPreparedLongConversationAndClarification() throws {
        launch()
        let option = app.buttons["火车"]
        try XCTSkipUnless(option.waitForExistence(timeout: 3), "需要专用长对话与澄清样本")
        option.tap()
        XCTAssertTrue(option.isSelected)
        XCTAssertTrue(app.buttons["提交回答"].isEnabled)
        let chat = app.scrollViews.firstMatch
        chat.swipeDown()
        let latest = app.buttons["回到最新消息"]
        XCTAssertTrue(latest.waitForExistence(timeout: 5))
        latest.tap()
        XCTAssertTrue(option.isHittable)
        capture("对话与澄清选项")
        let thought = app.buttons["思考过程"].firstMatch
        if !thought.isHittable { chat.swipeDown() }
        let disclosure = try XCTUnwrap(app.buttons.matching(identifier: "思考过程").allElementsBoundByIndex.last(where: { $0.isHittable }))
        XCTAssertLessThan(disclosure.frame.width, app.frame.width / 2)
        disclosure.tap()
        capture("思考过程展开")
    }

    func testHeadersStayInPlaceWhileScrolling() throws {
        launch()
        for page in ["记忆", "回忆", "Token 用量"] {
            if page == "Token 用量" { try tap("设置") }
            try tap(page)
            if page == "记忆" { try tap("原文") }
            let button = app.buttons[page == "Token 用量" ? "上一期" : "前一天"]
            XCTAssertTrue(button.waitForExistence(timeout: 5))
            let y = button.frame.midY
            let list = app.collectionViews.firstMatch
            XCTAssertTrue(list.waitForExistence(timeout: 3))
            list.swipeUp()
            list.swipeUp()
            XCTAssertEqual(button.frame.midY, y, accuracy: 2, page)
            XCTAssertTrue(button.isHittable, page)
            button.tap()
            if page == "记忆" { try tap("概览") }
            if page == "Token 用量" { try tap("周") }
            capture(page + "固定筛选操作")
            if page != "Token 用量" { try tap("关闭") }
        }
    }

    func testPreparedTranscriptChronology() throws {
        launch()
        try tap("记忆")
        try tap("概览")
        let topic = app.buttons.containing(NSPredicate(format: "label CONTAINS %@", "排序验收主题")).firstMatch
        try XCTSkipUnless(topic.waitForExistence(timeout: 3), "需要分段转写排序样本")
        try tap("原文")
        let lines = ["第一段出发", "第二段抵达", "第三段返程"].map { app.staticTexts[$0] }
        for line in lines { XCTAssertTrue(line.waitForExistence(timeout: 3)) }
        XCTAssertLessThan(lines[2].frame.midY, lines[1].frame.midY)
        XCTAssertLessThan(lines[1].frame.midY, lines[0].frame.midY)
        try tap("概览")
        topic.tap()
        for line in lines { XCTAssertTrue(line.waitForExistence(timeout: 3)) }
        XCTAssertLessThan(lines[0].frame.midY, lines[1].frame.midY)
        XCTAssertLessThan(lines[1].frame.midY, lines[2].frame.midY)
    }

    func testComposerOnlyEnablesSendingForText() throws {
        app.launchArguments = ["-memorySetupComplete", "YES", "-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN"]
        app.launch()
        let action = app.buttons["chat-composer-action"]
        XCTAssertTrue(action.waitForExistence(timeout: 5))
        XCTAssertEqual(action.label, "发送")
        let field = app.descendants(matching: .any)["chat-input"].firstMatch
        field.tap()
        if action.isEnabled {
            field.typeKey("a", modifierFlags: .command)
            field.typeText(XCUIKeyboardKey.delete.rawValue)
        }
        XCTAssertFalse(action.isEnabled)
        field.typeText("Test")
        XCTAssertTrue(action.isEnabled)
        XCTAssertFalse(app.buttons["语音输入"].exists)
        let collapse = app.buttons["chat-collapse"]
        XCTAssertTrue(collapse.isHittable)
        collapse.tap()
        XCTAssertFalse(collapse.exists)
        XCTAssertEqual(field.value as? String, "Test")
        field.tap()
        XCTAssertTrue(collapse.waitForExistence(timeout: 3))
        XCTAssertEqual(field.value as? String, "Test")

    }

}
