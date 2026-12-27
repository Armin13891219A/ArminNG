# 🔐 سیاست امنیت / Security Policy

## 📬 گزارش آسیب‌پذیری / Reporting a vulnerability

لطفاً آسیب‌پذیری امنیتی را در issue عمومی گزارش نکنید ⛔
از قابلیت **Private vulnerability reporting** گیت‌هاب در تب Security همین مخزن استفاده کنید تا گزارش خصوصی بماند 🔒

Please do not report security vulnerabilities in a public issue.
Use GitHub **Private vulnerability reporting** in this repository's Security tab instead.

در گزارش، نسخه اپ، مراحل بازتولید و اثر احتمالی را بنویسید. کانفیگ واقعی، لینک ساب شخصی، توکن یا کلید خصوصی نفرستید 🔑

## ✍️ امضای انتشار / Release signing

- APKهای رسمی با گواهی Release پروژه امضا می‌شوند و فینگرپرینت SHA-256 آن در README منتشر شده است.
- مانیفست آپدیت با Ed25519 امضا می‌شود؛ کلید عمومی راستی‌آزمایی در README است.
- کلید خصوصی امضا و رمز keystore هرگز داخل مخزن یا CI نیستند.
- اگر APKای با امضای متفاوت دیدید، آن را رسمی حساب نکنید و گزارش دهید 🚨

## 🧭 نسخه‌های پشتیبانی‌شده / Supported versions

فقط آخرین نسخه منتشرشده اصلاح امنیتی می‌گیرد. همیشه از بخش Releases به‌روز کنید ⬇️
