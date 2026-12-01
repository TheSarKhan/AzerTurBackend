# Test üçün demo məzmun

Yalnız **Test** mühiti üçündür (skript Prod-a qarşı işləməkdən imtina edir). Hamısı API üzərindən gedir, ona görə real validasiya, bildiriş və komissiya məntiqi işləyir.

| Fayl | Nə edir |
|---|---|
| `seed_demo.py` | 11 elana foto, Qafqaz Tur üçün əməkdaşlar, 5 şirkətə müştərilər, təxminən 60 günlük rezervasiya tarixçəsi (tamamlanmış, təsdiqlənmiş, yeni, ləğv), ödəniş, geri qaytarma, xərc, marketplace rezervasiyaları (komissiya ilə), səyahət sorğuları və təkliflər. Tarixlər sonradan SQL ilə geriyə çəkilir. |
| `seed_demo.py --photos` | Yalnız fotolar |
| `seed_demo.py --rebalance` | Mövcud tarixçədə xərcləri yenidən yaradır və qalıq ödənişləri əlavə edir (maliyyə nisbətini real saxlamaq üçün) |
| `seed_commissions.py` | Bir neçə marketplace rezervasiyasını tamamlayır (komissiya "hesablanıb" olur), admin kimi hər şirkət üçün hesablaşma yaradıb təqdim edir və bəzilərində ödəniş qeyd edir |
| `seed_content.py` | `docs/legal`-dakı hüquqi səhifələri və FAQ-nı admin API ilə yayımlayır |
| `photos/` | Elan fotoları (Wikimedia Commons). Müəllif və lisenziya `photos/credits.json`-dadır; Marketplace bunu `/photo-credits` səhifəsində göstərir |

```sh
DEPLOY_HOST=root@185.176.254.76 python3 deploy/seed/seed_demo.py
ADMIN_EMAIL=... ADMIN_PASSWORD=... python3 deploy/seed/seed_content.py test
```

Skript təkrar işləyəndə boş yerdə doldurmur: Qafqaz Tur-da 25-dən çox müştəri varsa dayanır (`--force` ilə keçmək olar).
Hüquqi mətnlər layihə mətnləridir: Prod-da yayımlamazdan əvvəl hüquqşünas yoxlamalıdır.
