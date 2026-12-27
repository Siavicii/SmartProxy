# راهنمای مشارکت

## ساختار پروژه
- مخزن اندروید منبع اصلی است؛ هسته مشترک وب در `app/src/main/assets/www` قرار دارد و به نسخه‌های PWA، کروم و ویندوز همگام می‌شود.
- هر ماژول فایل جدا دارد (هسته تقویم، بازار، آب‌وهوا و...)؛ تغییر را در همان ماژول مربوط انجام دهید.

## قبل از ارسال تغییر
1. تست‌ها را اجرا کنید:
   `node --test tests/calendar-core.test.mjs tests/backup-sanitize.test.mjs tests/holidays-doc.test.mjs tests/proxy-worker.test.mjs tests/dispatcher.test.mjs`
2. هندلر درون‌خطی (`onclick` و مانند آن) اضافه نکنید؛ از `data-action` و دیسپچر مرکزی استفاده کنید.
3. فایل JS تازه را به ترتیب اسکریپت‌ها در `index.html`، پیش‌ذخیره `sw.js` و فهرست‌های همگام‌سازی در `scripts/sync_all_platforms.py` اضافه کنید.
4. نسخه را فقط با `scripts/bump_version.py` بالا ببرید و README و CHANGELOG را هم‌زمان به‌روز کنید.

## گزارش خطا و پیشنهاد
از قالب‌های آماده Issue استفاده کنید و نسخه برنامه و پلتفرم را بنویسید.
