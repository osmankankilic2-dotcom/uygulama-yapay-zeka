# Aslan AI 11.0.5

Android uygulamasının Kotlin kaynakları, testleri, Android kaynakları, Gradle yapılandırması ve araçları.

Bu kaynak deposu APK, imza anahtarı, hazır Ubuntu imajı, derlenmiş .so dosyaları veya Gradle Wrapper JAR'ı içermez. Gradle 9.9.4 kurulu bir ortamda `gradle wrapper` ile başlatıcıyı oluşturabilirsiniz. Yerleşik terminal için ARM64 yerel kütüphaneleri ve Ubuntu imajı ayrıca hazırlanmalıdır.

PRoot ve Talloc kaynak arşivlerini edinmek için `python3 tools/restore_upstream.py` çalıştırın. Betik indirmeleri 11.0.5 paketindeki SHA-256 değerleriyle karşılaştırır. Ubuntu paketleme aracı `tools/pack_ubuntu.py` altındadır.
