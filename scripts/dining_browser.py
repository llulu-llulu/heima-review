"""Optional Chromium checks for the disposable dining fixture. See docs/dining.md."""
import os

from playwright.sync_api import expect, sync_playwright


def check_history(base, token):
    """Use a fresh test account. Exercise the real HTTP endpoints and page."""
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))
        page = browser.new_page(viewport={"width": 390, "height": 844})
        errors = []
        page.on("pageerror", lambda exc: errors.append(str(exc)))
        page.goto(base + "/dining.html")
        page.evaluate("token => sessionStorage.setItem('token', token)", token)
        page.reload()
        rows = page.locator("#history li")
        details = page.locator("#orderInfo")
        expect(page.locator("#historyStatus")).to_have_text("没有符合条件的订单。")
        page.select_option("#mode", "DELIVERY")
        for number in range(6):
            page.get_by_label("番茄鸡蛋饭份数").fill("1")
            page.get_by_label("配送地址").fill(f"示例楼 {number} 层")
            page.click("#submit")
            expect(details).to_contain_text(f"示例楼 {number} 层")
            expect(details).to_contain_text("¥18.00")
            if number == 0:
                expect(details).to_contain_text("待支付", timeout=16000)
                expect(page.locator("#pay")).to_be_enabled()
            page.click("#cancel")
            expect(details).to_contain_text("已取消")
            expect(page.locator("#pay")).to_be_disabled()

        page.reload()
        expect(rows).to_have_count(5)
        page.click("#more")
        expect(rows).to_have_count(6)
        expect(page.locator("#more")).to_be_hidden()
        expect(page.locator("#history")).not_to_contain_text("示例楼")
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
        rows.last.get_by_role("button", name="查看详情").click()
        expect(details).to_contain_text("示例楼")
        expect(page.locator("#cancel")).to_be_disabled()

        page.set_viewport_size({"width": 1200, "height": 850})
        page.select_option("#filter", "PAID")
        expect(page.locator("#historyStatus")).to_have_text("没有符合条件的订单。")
        expect(rows).to_have_count(0)
        page.select_option("#filter", "CANCELLED")
        expect(rows).to_have_count(5)
        page.click("#more")
        expect(rows).to_have_count(6)
        assert not errors, errors
        browser.close()
    print("Dining browser checks passed.")
