import okhttp3.OkHttpClient;
import org.schabi.newpipe.extractor.*;
import org.schabi.newpipe.extractor.downloader.*;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.localization.*;
import org.schabi.newpipe.extractor.stream.*;
import java.io.IOException;
import java.util.*;

/** NewPipeExtractor v0.27.1 on plain JVM: resolve audio streams and try to fetch the first 500 KB. */
public class NpTest {
    static final OkHttpClient C = new OkHttpClient.Builder().build();
    static class D extends Downloader {
        @Override public org.schabi.newpipe.extractor.downloader.Response execute(org.schabi.newpipe.extractor.downloader.Request r) throws IOException, ReCaptchaException {
            okhttp3.RequestBody body = r.dataToSend() != null ? okhttp3.RequestBody.create(r.dataToSend()) : null;
            okhttp3.Request.Builder b = new okhttp3.Request.Builder().url(r.url()).method(r.httpMethod(), body);
            r.headers().forEach((k, v) -> v.forEach(x -> b.addHeader(k, x)));
            if (r.headers().get("User-Agent") == null) b.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0");
            try (okhttp3.Response res = C.newCall(b.build()).execute()) {
                if (res.code() == 429) throw new ReCaptchaException("429", r.url());
                String s = res.body() != null ? res.body().string() : null;
                Map<String, List<String>> h = new HashMap<>(); res.headers().toMultimap().forEach(h::put);
                return new org.schabi.newpipe.extractor.downloader.Response(res.code(), res.message(), h, s, res.request().url().toString());
            }
        }
    }
    public static void main(String[] a) throws Exception {
        NewPipe.init(new D(), new Localization("en", "US"), new ContentCountry("US"));
        for (String id : a) {
            System.out.println("== " + id);
            try {
                StreamInfo si = StreamInfo.getInfo("https://www.youtube.com/watch?v=" + id);
                System.out.println("title=" + si.getName() + " dur=" + si.getDuration() + " audioStreams=" + si.getAudioStreams().size());
                for (AudioStream s : si.getAudioStreams())
                    System.out.println("  itag=" + s.getItag() + " " + s.getFormat() + " br=" + s.getAverageBitrate() + " delivery=" + s.getDeliveryMethod() + " url=" + (s.getContent() != null ? s.getContent().substring(0, 60) : null));
                AudioStream best = si.getAudioStreams().stream().filter(s -> s.getDeliveryMethod() == DeliveryMethod.PROGRESSIVE_HTTP).findFirst().orElse(null);
                if (best != null) {
                    String uu=best.getContent(); System.out.println("  url params: c="+java.util.regex.Pattern.compile("[?&]c=([^&]*)").matcher(uu).results().map(m->m.group(1)).findFirst().orElse("?")+" pot="+uu.contains("pot=")+" n="+uu.matches(".*[?&]n=.*")+" ratebypass="+uu.contains("ratebypass")+" ip="+uu.replaceAll(".*[?&]ip=([^&]*).*","$1"));
                    okhttp3.Request rq = new okhttp3.Request.Builder().url(best.getContent()).header("Range", "bytes=0-511999").build();
                    try (okhttp3.Response r = C.newCall(rq).execute()) { System.out.println("  download first 500KB: HTTP " + r.code() + " bytes=" + r.body().bytes().length); }
                }
            } catch (Throwable t) { System.out.println("  FAIL " + t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()).split("\n")[0]); }
        }
    }
}
