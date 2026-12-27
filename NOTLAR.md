# Aslan AI Asistan 9.0.0.0

## 9.0.0.0

- Ayarlar → Terminal ve OpenCode → Yerleşik Ubuntu ile ARM64 telefona kurun. Sürümü denetleyin, canlı modelleri getirin, modeli deneyin ve sohbet veya görev ajanı olarak seçin. Katalogda yer alan bir modelin kotası tükenmiş olabilir. Test ortamında OpenCode 2.6.7 sunucusu 9 model verdi, Big Pickle isteği HTTP 429 döndürdü. Telefon üzerinde ayrıca deneyin.
- “Ne yapabilirsin?” yanıtı ayarlara ve izinlere göre hazırlanır. “Konuşma hızını 1,3 yap” veya “OpenCode ayarlarını aç” diyebilirsiniz.
- Rutinler ve Şarj bölümünde düşük ve yüksek pil uyarıları ayrı çalışır. “Pilim yüzde 20’ye düşünce şarja tak de” veya “Şarjım %80 olunca hazır söyle” diyebilirsiniz. Her uyarı için ses dosyası ya da telefonda kurulu konuşma motoru seçilebilir. Android pil takibini durdurursa uygulamayı yeniden açın.
- Sağlayıcılar ve API bölümünden anahtarı kaydedin. Özel adresler OpenAI uyumlu olmalıdır. Model listesini yenileyin. Kayıtlı liste son başarılı sorgudan kalabilir. Geçersiz anahtar, kota ve boş katalog farklı hata durumlarıdır.
- Terminal ajanı yapılandırılmış komut bekler. Modelin düşünce alanları çıktı veya komut olarak kullanılmaz.

- Terminal ekranında ortamı seçin. “Paketler” düğmesi veya “Terminalde hangi paketler yüklü?” komutu Android kabuğunda çalıştırılabilir araçları, Ubuntu ve Termux ortamlarında kurulu paketleri sorgular. Terminal ekranına doğrudan komut da yazabilirsiniz. Serbest Türkçe istekler için “Ajanı aç” seçeneğini kullanın.
- Terminal ajanı komut, ortam, çıkış kodu ve gerçek çıktıyı gösterir. Basit sorgular model gerektirmez. Çok adımlı bir istek için komut çıktısının ilk kısmı seçtiğiniz modele iletilebilir. Gizli bilgiler içeren dosyalar için ajan kullanmayın. Ekran denetimi ve terminal izinleri ayrıdır.
- Canlı modda “Birini ara” veya “Birine mesaj at” diyebilirsiniz. Aslan eksik bilgileri sorar. SMS ve WhatsApp arasında seçim yapabilirsiniz. Onay istendiğinde “Evet” ya da “İptal” deyin. Telefon kilitliyken canlı onay alınmaz. Android izinleri ve WhatsApp kısıtları geçerlidir.
- Yeni aslan simgesi ve yatay logo eklendi. Android 12 ve üzerinde sistem açılış ekranı yalnız simgeyi gösterir.
- Uygulama kimliği com.aslan.assistant, sürüm kodu 18. Derleme için JDK 21, Android SDK 37.2 ve Build Tools 37.0.0 ile proje kökünde ./gradlew testDebugUnitTest assembleRelease çalıştırın. İmzalama dosyalarını kaynak klasörüne koymayın.

## 8.0.0.8

- Tek giriş alanına soru veya komut yazın. Canlı konuşma ve asistan penceresi de aynı yönlendirmeyi kullanır. Doğal dilde komut tanıma Türkçe kalıplarla çalışır. Yanıt başlığından tamamını, kod kartından tek bloğu, metni basılı tutarak bir kısmını kopyalayabilirsiniz.
- Ayarlar → Rutinler ve Şarj → Şarj bağlantısını sesli duyur seçeneğini açın. Takma ve çıkarma için ayrı ayrı Ses seç, Dene ve Kaldır düğmeleri vardır. Kayıtlar 20 MB ile sınırlıdır. Uygulama özel bir kopya saklar. Kaldır düğmesi asıl dosyaya dokunmaz. Ses kaydı önceliklidir. Dosya yoksa yazdığınız metin okunur. Pil yüzdesi için {pil} kullanın. İkisini de boş bırakırsanız o olay sessiz kalır.
- Ayarlar → Arama ve SMS altında bildirim erişimini açın, otomatik okumayı ve isterseniz yalnız mesajları seçin. Grup özetleri, gizli bildirimler ve aynı bildirimin değişmeyen güncellemeleri okunmaz. Telefon çaldığında özel cümle için gelen arama duyurusunu açın ve telefon durumu iznini verin. Arayanın numarasını veya çağrı geçmişini okumaz.
- Şarj, bildirim ve gelen arama için ayrı kurulu Android konuşma motorları ve Türkçe sesler seçilebilir. Dinle ile deneyin. Çevrimiçi sesler metni sağlayıcıya iletebilir. Ses seviyesini ve telefonun pil kısıtlamalarını kontrol edin.
- Arama için “Ali’yi ara”, SMS için “SMS Ali: Yoldayım gönder”, WhatsApp için “WhatsApp Ali’ye Yoldayım yaz” kullanın. “Arama izni ver” ve “Kişiler” farklı Android izinleridir. WhatsApp ekranında doğru alıcı ve metin doğrulanamadığında otomatik gönderim yapılmaz. Zamanlanmış WhatsApp işlemi bildirime dokunarak açılan taslaktır.
- Terminalde ortamı seçip doğrudan komut girin veya “Aslan komutu hazırlayıp çalıştırsın” seçeneğini açın. Örnekler arasında “Termux’ta uname -a çalıştır”, “Ubuntu’da dosyaları listele” ve “Her gün saat 09:30 terminalde pwd çalıştır” bulunur. Rutinler ve Şarj bölümünde komutu denetleyip devre dışı bırakabilirsiniz. Çalıştırma saatinde gereken onaylar geçerlidir.
- Terminal işlemi için erişilebilirlik gerekmez. Termux seçilirse telefonunuzda [Termux 0.109 veya üstü](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent), RUN_COMMAND izni ve Termux’un allow-external-apps ayarı gerekir. Sonuç 90 saniyede gelmezse komutun çalışıp çalışmadığı belirsizdir. Yeniden başlatmadan önce kontrol edin. Yerleşik Ubuntu 64 bit ARM cihaz gerektirir.
- Ayarlar → Modeller ve Yedekler altında görsel modeli ve yedek sırasını seçin. Bilinen metin modellerine resim gönderilmez. Uygun olduğunda aynı sağlayıcının ücretsiz görsel modelleri de denenir. Sağlayıcılar arasında geçiş yalnızca seçtiğiniz yedeklere yapılır. Kimlik doğrulama hatası geçişi durdurur. Görsel reddedilirse sıradaki uygun model denenir. Görüntü için seçtiğiniz sağlayıcı işlem sırasında resmi alır.
- Android’in izinleri, kilit ekranı ve arka plan sınırları geçerlidir. Telefonun üreticisine bağlı olarak pil tasarrufu rutinleri geciktirebilir. Android tarafından zorla durdurulan uygulamayı yeniden açın. Özel teslim arşivindeki imzalama dosyalarını paylaşmayın.

## 8.0.0.7

- Yetki ve Güvenlik bölümünde telefon ile terminal için ayrı yetki seçilir. Tam yetkide uygulama onayı gösterilmez. Orta yetki, mesaj gönderme ve silme gibi kritik ekran adımlarını ve kurulum gibi kritik komutları sorar. Her Adımda modu onayları her ekran adımına ve terminal komutuna uygular. Android izinleri işletim sistemi tarafından yönetilir.
- Terminal ekranındaki Çalıştır ve mobil asistanın sesli terminal komutları, seçili yetkiyi uygular. Terminalde bekleyen ajan soruları aynı ekrandan yanıtlanabilir.
- Rutinler ve Şarj sekmesinde şarj izleme bildirimi ve iki ses denemesi bulunur. Android şarj bağlantısındaki değişikliği bildirir, asistan kayıtlı cümleyi okur. Android asistanı zorla durdurduysa uygulamayı yeniden açın.
- Bu sürümdeki özel teslim arşivi imza anahtarı ve parola bilgileri içerir. APK’yı paylaşırken yalnızca APK dosyasını kullanın.

## 8.0.0.6

- Arama ve SMS sekmesinde Android izinlerini ve Tam Yetkiyi açın. Bu modda kaydedilen yeni arama ve SMS görevleri zamanında otomatik başlatılır. Daha önce bildirim olarak kaydedilmiş görevler aynı şekilde çalışır.
- “Saat 18:30 Ayşe’yi ara”, “Saat 19:00 SMS Ayşe: Eve geldim gönder” ve “SMS Ayşe: Eve geldim gönder” komutları desteklenir. Tam Yetki kapalıysa SMS taslağı veya zamanlı işlem bildirimi kullanılır.
- Kilitli telefonda WhatsApp için bildirimden taslak açılır. Android ve operatör ayarları arama veya SMS’i engelleyebilir. SMS için çift SIM kullanılan cihazlarda varsayılan hattı seçin.
- “Telefonumu şarja taktığımda günaydın söyle” gibi bir komut Rutinler ve Şarj sekmesindeki cümleyi kaydeder.
- Modeller ve Yedekler, Terminal ve OpenCode ile Gmail ve YouTube ayrı sekmelerdedir.

## Hızlı başlangıç

- Ayarlar → Modeller ve Yedekler → Kota ve yedekler altında otomatik geçişi açın. Önce kullanmak istediğiniz yedeğe dokunun. Daha sonra diğerlerini sırayla seçin. Bir sağlayıcıyı kaldırıp yeniden seçerseniz son sıraya geçer.
- Yedekler başlangıçta boş. Bu liste, görev profili ve tek sağlayıcıyla çalışan model istekleri için geçerli. Görev profili kapalıyken kullanılan eski varsayılan uç nokta havuzunun kendi öncelikleri vardır. Terminal komutları, yerel ajanlar ve ses çözümleme bu yeni sıraya dahil değildir.
- HTTP 429 alan model bir dakika, 408 ve 5xx alan model on saniye bekletilir. Sonraki uygun modele geçerken kasıtlı gecikme uygulanmaz. Yanıt süresi sağlayıcıya ve ağa bağlıdır. 401 ve 403 hatalarında anahtarınızı kontrol edin. Yedekler isteğin konuşma geçmişini ve destekleniyorsa görselini alabilir. Kişisel anahtarlar ücret doğurabilir.
- OpenRouter için kendi anahtarınızı kaydedin ve Ücretsiz havuzu kullan seçeneğine dokunun. openrouter/free model seçimini servise bırakır. Adı :free ile biten bir model kaldırılmışsa ya da kota hatası verirse bu havuz da denenir. Aynı hesabın toplam kotası geçerlidir. https://openrouter.ai/openrouter/free
- Özel URL için HTTPS taban adresini kaydedin. Ardından gerekiyorsa o sunucuya ait anahtarı ve model kimliğini girin. Canlı liste OpenAI uyumlu /models yanıtı gerektirir. Sunucu adresi değiştiğinde önceki anahtar silinir.
- Ayarlar → Gmail ve YouTube → Google hesabı bölümünde Gmail ve YouTube için okuma izinlerini seçin ve Google ile bağlan düğmesine dokunun. Gmail son iletilerin gönderen ve konu bilgilerini, YouTube kanal özetini okur. Hesaptan e-posta gönderme veya video düzenleme izni alınmaz.
- Uygulamanın yayıncısı Google Cloud projesinde Gmail API ve YouTube Data API v3 hizmetlerini etkinleştirmeli, OAuth izin ekranını ve Android istemcisini yapılandırmalı. Paket com.aslan.assistant ve imza SHA-1 değeri EB:4C:07:9D:3B:E5:D5:13:93:40:BD:60:FE:E2:A0:9F:91:21:29:64. Test modunda test kullanıcılarını tanımlayın. Genel dağıtım için Google doğrulaması gerekebilir. https://developers.google.com/identity/authorization/android
- Kişiler ve bildirim izinleriyle “Saat 18:30 Ayşe’yi ara”, “Saat 18:45 SMS Can: yoldayım gönder” veya “Saat 19:00 WhatsApp Ayşe’ye eve geldim yaz” komutlarını deneyin. Tam ad ya da doğrudan numara kullanın. Kişi adından sonra iki nokta da kullanılabilir. Rutin telefonun yerel saatine göre kaydedilir. Kayıtlı numara ve taslak uygulamanın özel tercih dosyasında kalır. İsterseniz görevi zamanlanmış görevlerden silin. Yakın zamanlama için Arama ve SMS sekmesinde Zamanında çalıştırma iznini açın. Tam Yetki kapalıysa ve WhatsApp görevlerinde işlemi bildirimden tamamlarsınız. Kilit otomatik açılmaz.
- Şarj bağlantısını sesli duyur ayarında {pil} o andaki yüzdeyi okur. Uygulama süreci çalışırken etkindir. Ses artırma tuşuyla başlatmada 2–5 basış seçilebilir. Erişilebilirlik servisinin tuş olaylarını alması gerekir.
- Ekran denetimini kapatarak arka planda desteklenen API işlemlerini kullanabilirsiniz. Başka bir uygulamanın ekranında dokunma ve yazma, öndeki uygulamayı etkiler. Android arka plan sürecini sonlandırabilir.

## OpenCode Mobile karşılaştırması

[Eslamasabry/opencode-mobile-next](https://github.com/Eslamasabry/opencode-mobile-next) telefonda Ubuntu ve PRoot kullanır. [alvarolorentedev/opencode-mobile](https://github.com/alvarolorentedev/opencode-mobile) ve [dzianisv/opencode-mobile](https://github.com/dzianisv/opencode-mobile) çalışan bir sunucuya bağlanır. AslanAI kendi Ubuntu imajını ve komut konsolunu kullanır. Otomatik yönetilen sürekli bir OpenCode sunucusu içermez.

## Terminal kurulumu

Terminal ekranında üç farklı seçenek var.

- **Yerleşik Kabuk** Android komutlarını çalıştırır. Buradaki `opencode models` ve `opencode run` kısayolları doğrudan Zen’e bağlanır.
- **Ubuntu • Yerleşik** ARM64 telefonlarda Ubuntu Base 24.04.4 ve OpenCode CLI 2.6.7 dosyalarını APK’dan uygulamaya özel depolamaya açar. İlk kullanımda Kur ve denetle düğmesine basın. En az 570 MB boş alan gerekir. Kurulum testi başarıyla biterse aşağıdaki komutları tek tek deneyin.
- **Termux** ve onun Ubuntu seçeneği haricidir. Termux yüklü değilse bunlara gerek yoktur.

```bash
cat /etc/os-release
opencode --version
opencode models --standalone
opencode run --standalone -m opencode/deepseek-v4.1-flash-free "Yalnızca merhaba de"
```

Ubuntu Base masaüstü içermez. PRoot çekirdek desteğine ve Android üreticisinin uygulama güvenliği ayarlarına bağlıdır. PRoot gerçek root yetkisi sağlamaz. Kabuk her komut için ayrı süreç başlatır. Tam ekran etkileşimli arayüz gerektiren uygulamalar bu konsolda desteklenmez. OpenCode yerel oturum geçmişi veya önbellek yazabilir. Ubuntu içinde yalnızca güvendiğiniz komutları çalıştırın.

CLI model listesi döndürmezse uygulama ayrı bir başlıkla Zen’in internet kataloğunu gösterir. Listede görünmek o anda ücretsiz kullanım kotası olduğu anlamına gelmez. Modelin sunucuda çalışması için internet gerekir. Terminal kurulumu sağlayıcı kotasını değiştirmez.

## Anahtar ve hız ayarları

Ayarlar → Gelişmiş → Yapay Zekâ ve API içinde Gemini veya OpenRouter seçip anahtarı kaydedin. OpenRouter anahtarı ile hesap kataloğu, anahtarsız olarak herkese açık önizleme alınır. Önizleme anahtar doğrulaması değildir. İsteğe uygun model görünmüyorsa canlı listeyi yenileyip başka model seçin. Gemini metin isteklerinde yalnızca generateContent destekli modeller kullanılır.

Ayarlar → Ses ve Dinleme → Google konuşma tanıma seçeneğine dokunursanız cihazda Google sesli okuma motoru da varsa seçilir. Google ses tanıma için internet kullanabilir. Daha sonra farklı bir okuma motoru seçebilirsiniz. Basit sorular için otomatik web araştırması azaltıldı. Araştırma kaynakları aynı anda istenir. Sohbet talimatı, kimlik sorulmadıkça tanıtım yapmadan yanıt vermeyi ister.

OpenCode CLI ile ARM64 emülasyonunda DeepSeek V4.1 Flash Free isteği sunucuya ulaştı ve ücretsiz kullanım sınırı hatası döndürdü. Bash ve OpenCode sürüm kontrolleri geçti. Telefonun Android çekirdeğinde PRoot çalışması henüz doğrulanmadı.

## Paket kaynakları

- https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.4-base-arm64.tar.gz
- https://github.com/anomalyco/opencode/releases/tag/v2.6.7
- https://github.com/termux/proot/tree/v5.1.107.105
- https://packages.termux.dev/apt/termux-main/

Ubuntu ve OpenCode dosya özetlerini doğrulayan paketleme aracı tools/pack_ubuntu.py içindedir. Yeniden oluşturmak isterseniz Ubuntu arşivini ubuntu.tar.gz ve OpenCode Linux ARM64 arşivini oc.tar.gz adıyla aynı dizine koyup proje kökünden `python3 tools/pack_ubuntu.py DİZİN` çalıştırın. Hazır imaj kaynak paketine dahildir. PRoot, talloc ve paylaşımlı bellek kütüphanesinin derleme tarifleri tools/upstream içerisinde bulunur. Ubuntu bileşenlerinin lisansları imajın /usr/share/doc dizininde mevcuttur.

## Termux gerektirmeyen kullanım

Menüden Yerleşik Terminal ve Ajan ekranını açın. Yerleşik Kabuk seçiliyken Android'in /system/bin/sh kabuğu uygulama yetkileriyle çalışır. Her komut ayrı süreçte çalışır. Etkileşimli tam ekran programlar ve sürekli klavye girişi isteyen komutlar desteklenmez. Dosya oluşturma ve indirme komutları depolama kullanabilir.

| Komut | İşlev |
| --- | --- |
| `help` | Komut yardımı |
| `pwd`, `ls -la`, `cd ..` | Çalışma dizini ve dosyalar |
| `free-ai Merhaba` | APIsFreeLLM üzerinden metin yanıtı |
| `opencode models` | Canlı OpenCode Zen kataloğu |
| `opencode run Merhaba` | Seçilen Zen modeline soru |
| `opencode run -m big-pickle Merhaba` | Belirli bir Zen modeline soru |
| `opencode local models` | Çalışan harici OpenCode sunucusundaki modeller |
| `opencode local run Merhaba` | Harici OpenCode ajanına görev |

Zen istemcisi doğrudan HTTP ile çalışır. Tam CLI Ubuntu seçeneğindedir. Zen terminalinde yanıtlar komut olarak otomatik yürütülmez. Otonom AI Komut ayrı çalışır ve terminal yetki ayarlarına tabidir. Sorularınız ilgili sunucuya gider. Gizli bilgilerinizi terminale veya bulut modellerine yazmayın.

## Göreve göre modeller

Ayarlar'ın son bölümündeki görev profilini açın. Tek sağlayıcı seçmişseniz görev yönlendirmesi durur. Yalnızca kendi anahtarınızı kullanma ayarı açıksa profil etkinleşmez. Ses seçimi ayrıdır.

- Sohbet ve canlı konuşmalar için APIsFreeLLM free-ai seçilidir. Türkçe örnek isteği yanıtlandı. Modelin parametre sayısı ve filtreleme politikası doğrulanamadı.
- Metin tabanlı telefon görevleri için Kilo Code kilo-auto/free seçilidir. JSON denemesi başarılı oldu. Terminal → OpenCode → Zen’i görev ajanı yap ile değiştirebilirsiniz.
- Fotoğraflar, ekran görüntüsü içeren görevler ve video kareleri için OVHcloud Qwen3.5-9B seçilidir. Ekran görüntüsü ayrıca izin gerektirir.
- Araştırma ve içerik üretimi için LLM7 gemma4:31b seçilidir. Denemede yanıt verdi ancak sonraki istekte kota hatası alındı.
- Konuşma tanıma cihazda kalabilir. OVHcloud Whisper seçilirse mikrofon verisi buluta gönderilir. OVHcloud görsel ve ses isteklerinde test sırasında 429 döndü.
- Video inceleme seçilen videodan altı kareyi birleştirerek tek görsel gönderir. İsteğe bağlı ses analizi kısa ses parçalarını OVHcloud’a gönderir. Uzak sunucuların veri saklama koşulları geçerlidir.

Gerçek cihazda kurulum, ses, bildirimler, erişilebilirlik, video ve Termux denenmedi.

## Teknik kaynaklar

- https://github.com/anomalyco/opencode/blob/dev/packages/core/src/plugin/provider/opencode.ts
- https://github.com/termux/termux-packages/blob/master/packages/opencode/build.sh
- https://api.apisfreellm.com/v1/models
- https://api.kilo.ai/api/gateway/models
- https://oai.endpoints.kepler.ai.cloud.ovh.net/v1/models
- https://api.llm7.io/v1/models
- https://opencode.ai/zen/v1/models

## Deneme adımları

1. Yapay zekâ ayarlarında OpenCode Zen’i seçin. Anahtarsız listede ücretsiz sohbet modellerini kontrol edin. Ücretsiz fiyatlandırma hesap gerekmeyeceğini garanti etmez. Sağlayıcı reddederse kendi anahtarınızı kaydedin. Katalog açılışta ve sağlayıcı veya anahtar değiştiğinde yenilenir.
2. Canlı sohbette uzun bir yanıt isteyin. Okuma bitene kadar mikrofonun açılmadığını, durdurunca sesin kesildiğini kontrol edin. Cihazda Türkçe konuşma verisi yüklü olmalı.
3. Görev düğmesini gizleyin. Bildirimden durdurma ve işlem onaylarını kontrol edin. Erişilebilirlik izni Android ayarlarından verilir. Ekranda başka uygulama açıkken arayüz işlemleri görünür olabilir.
4. Terminal ayarlarında yerleşik kabuk ve Termux komutlarını kapatın. Yeni komutlar engellenir. Harici OpenCode sunucusu ayrı bir ayardır.
5. Ekran görüntüsü varsayılan olarak kapalıdır. Açarsanız görüntü sağlayıcıya iletilebilir. Korunan ekranlarda görüntü alınmamalıdır.
6. Kilitliyken asistanı çağırın. Android kimlik doğrulaması iptal edilince asistan kapanmalı. Ses biyometrisi uygulanmadı.

## Derleme

JDK 21, Android SDK 37.2 ve Build Tools 37.0.0 gerekir. Android SDK lisansı onaylandıktan sonra proje kökünde `./gradlew assembleRelease testDebugUnitTest` çalıştırın. İmza anahtarı pakete dahil değildir. Debug imzası mevcut üretim sürümünü güncelleyemez.

## Doğrulama

OpenCode kataloğunda test sırasında sekiz ücretsiz uyumlu model görüldü. Big Pickle anahtarsız deneme isteğinde HTTP 429 döndürdü. Katalogda bulunması erişim garantisi vermiyor.

İmzalı sürümün paket adı `com.aslan.assistant`, sürüm kodu 13. Önceki kurulumun imzası farklıysa Android güncellemeyi reddeder. Veri kaybını önlemek için önceki uygulamayı kaldırmayın.

## OpenCode ve Ollama

Yerleşik Android kabuğu APK içindedir. Zen için Termux gerekmez. İkinci bir OpenCode kurulumu ve yerel Ollama Termux ile kullanılabilir. Termux’u güvenilir bir kaynaktan kurup önce bir kez açın. Aslan için Termux komut iznini verin. Termux’ta harici komutlara izin veren ayar, komut izni verdiğiniz diğer uygulamaları da etkiler. Yalnızca güvendiğiniz uygulamalara bu izni verin. Harici komutlar kapalıysa aşağıdaki komutları Termux içinde kendiniz kullanabilirsiniz.

### OpenCode

Ayarlar → Terminal ve OpenCode altında Zen’i doğrudan seçebilirsiniz. Bu yol internet kullanır. Yerel ajan için Termux’a OpenCode kur düğmesine basın. Paket kurulumunu Termux’ta tamamlayın. Ardından başlat düğmesini kullanın. Termux’ta bir parola belirleyin ve uygulamadaki parola kutusuna aynısını yazın. Bağlanıp seçtikten sonra Yapay zekâ ayarlarında model seçin. Yerel ajan da bulut sağlayıcısı kullanabilir ve oturum geçmişi saklayabilir.

Elle kurulum için Termux’ta aşağıdaki komutları kullanabilirsiniz.

```bash
pkg update && pkg install opencode
read -r -s -p 'OpenCode sunucu parolası: ' OPENCODE_SERVER_PASSWORD
export OPENCODE_SERVER_PASSWORD OPENCODE_SERVER_USERNAME=opencode
test -n "$OPENCODE_SERVER_PASSWORD" && opencode serve --hostname 127.0.0.1 --port 4096
```

### Ollama

Seçilen örnek model https://ollama.com/huihui_ai/qwen3.5-abliterated:35b adresindedir. Yaklaşık 24 GB indirme, ek boş alan ve yüksek RAM gerekir. Çoğu telefonda bu boyutta bir model çalışmayabilir. Yerel Ollama sunucusunu açık tutun. Cihazdaki diğer uygulamalar yerel porta erişebilir. Kullanım bittiğinde Termux’ta Ctrl+C ile durdurun.

```bash
pkg update && pkg install ollama
OLLAMA_HOST=127.0.0.1:11434 ollama serve
```

Başka bir Termux oturumunda, yalnızca indirmek istediğinizde çalıştırın.

```bash
ollama pull huihui_ai/qwen3.5-abliterated:35b
```

Ayarlar → Terminal ve OpenCode → Kurulumu denetle ve 35B’yi seç düğmesini kullanın. Telefonda yüklü daha küçük modeller de Ollama kataloğundan seçilebilir. Paket bulunabilirliği cihaz mimarisine ve Termux deposuna bağlıdır.
