package br.kevin.aviao;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.text.Editable;
import android.util.TypedValue;
import android.text.TextWatcher;
import android.content.res.Configuration;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {
    // Sem centro falso: só mostra aviões depois que a pessoa aperta o botão
    // de localização e o aparelho entrega a própria posição.

    static final int ROTA_DESCONHECIDA = 0;
    static final int ROTA_PROCURANDO = 1;
    static final int ROTA_ACHADA = 2;
    static final int ROTA_NAO_ACHADA = 3;
    static final int ROTA_ERRO = 4;

    static final int BUSCA_CICLO = 0;   // a cada 10 s, respeita espera
    static final long CICLO_BUSCA_MS = 10000;
    // Tolerância entre fontes: cada fonte enxerga um conjunto um pouco
    // diferente de aviões. Quem uma fonte viu continua no radar por até
    // 70 s mesmo se as próximas não o virem (ele volta quando a fonte
    // dele entrar de novo na rotação, a cada ~30 s). Só sai se ficar
    // ausente além disso ou sair do raio andando.
    static final long TOLERANCIA_AUSENCIA_MS = 110000;
    // Três fontes públicas sem chave, em rotação: cada ciclo usa a
    // próxima, então cada fonte só é chamada a cada ~30 s e o limite
    // gratuito de cada uma dura muito mais (rede com IP compartilhado
    // estoura limite rápido se martelar uma fonte só).
    static final int FONTE_OPENSKY = 0;
    static final int FONTE_ADSB_LOL = 1;
    static final int FONTE_ADSB_FI = 2;
    static final String[] NOME_FONTE = {"OpenSky", "adsb.lol", "adsb.fi"};
    static final long[] PAUSA_FONTE_MS = {90000, 45000, 45000};
    static final int BUSCA_FORCAR = 1;  // raio/posição novos, agrupado
    static final int BUSCA_RETRY = 2;   // tentativa marcada após falha
    static final int BUSCA_MANUAL = 3;  // botão Atualizar, imediato

    static class Aviao {
        // Congela a estimativa quando a pessoa pausa ou o app sai da tela,
        // pra posição não dar um salto quando voltar.
        static boolean movimentoPausado = false;

        String id = ""; // código fixo do transmissor (ICAO24/hex), quando a fonte manda
        String voo = "", registro = "", tipo = "", paisOrigem = "";
        String rotaTexto = "", rotaDetalhe = "";
        java.util.List<Aeroporto> rotaAeroportos = new ArrayList<>();
        int rotaEstado = ROTA_DESCONHECIDA;
        boolean rotaIncompativel = false;
        boolean callsignReal = false;
        double lat, lon, altM = -1, velKmh = -1, rumo = -1, rumoNariz = -1, distKm, rumoDeMim;
        boolean solo;
        double taxaVerticalFtMin = Double.NaN; // + sobe, - desce
        String squawk = "";
        boolean militar = false;
        // Campos readsb do painel do piloto (2.29): ausente = NaN/vazio,
        // linha ausente na tela, nunca inventado.
        double navAltM = Double.NaN, navRumo = Double.NaN;
        String navModos = "";
        double iasKmh = Double.NaN, tasKmh = Double.NaN, mach = Double.NaN;
        double oatC = Double.NaN, ventoDir = Double.NaN, ventoKmh = Double.NaN;
        String categoria = ""; // categoria ADS-B (A1..A7, B1..), quando vem
        // Identidade ADSBdb (só ao clicar): 0 nao buscou, 1 buscando, 2 achou, 3 nao achou
        int identidadeEstado = 0;
        String idTipo = "", idFabricante = "", idDono = "", idPaisIso = "", idRegistro = "";
        long posEmMs = 0; // quando a posição lat/lon foi medida pela fonte
        long vistoEmMs = 0; // última busca em que alguma fonte viu este avião
        int rumosSuspeitos = 0; // rumos absurdos seguidos (ver mesclarAvioes)
        RotaCache rotaCacheAplicado = null; // mesmo cache já aplicado: não refaz texto
        double rotaAplicadaLat = Double.NaN, rotaAplicadaLon = Double.NaN;

        // Posição mostrada na tela. Ela anda continuamente pela velocidade e
        // pelo rumo transmitidos e, quando chega dado novo, desliza até a
        // posição corrigida em vez de pular de uma vez. É o que tira a
        // tremida/pulo do painel a cada atualização.
        boolean exibicaoPronta = false;
        double exibLat, exibLon, exibVelKmh = -1, exibRumo = -1;
        long ultimoQuadroMs = 0;

        // Sem id, cada objeto tem identidade propria: dois "sem nome"
        // (ou mesmo callsign sem hex, longe um do outro) nunca viram
        // um so pela chave. No merge, o novo herda o uid do antigo
        // casado, entao selecao/etiqueta/cartao nao piscam.
        static final java.util.concurrent.atomic.AtomicLong SEQ_SEM_ID =
                new java.util.concurrent.atomic.AtomicLong(1);
        long uidSemId = SEQ_SEM_ID.getAndIncrement();
        String chave() {
            if (id != null && !id.isEmpty()) return "id:" + id;
            return "semid:" + uidSemId;
        }

        // Onde o dado da fonte diz que o avião está agora: posição medida
        // avançada pela velocidade/rumo até este instante (máx. 45 s, pra
        // não andar sozinho por muito tempo se a internet cair).
        double[] alvoAgora() { return alvoAgoraEm(new double[2]); }
        double[] alvoAgoraEm(double[] out) {
            if (solo || velKmh < 30 || rumo < 0 || posEmMs <= 0) {
                out[0] = lat; out[1] = lon; return out;
            }
            double dt = (System.currentTimeMillis() - posEmMs) / 1000.0;
            if (dt <= 0) { out[0] = lat; out[1] = lon; return out; }
            if (dt > 45) dt = 45;
            double km = velKmh / 3600.0 * dt;
            double rad = Math.toRadians(rumo);
            double dLat = km * Math.cos(rad) / 111.0;
            double dLon = km * Math.sin(rad)
                    / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(lat))));
            out[0] = Math.max(-90, Math.min(90, lat + dLat));
            out[1] = ((lon + dLon + 540) % 360) - 180; // cruza a linha de data
            return out;
        }

        void prepararExibicao() {
            double[] alvo = alvoAgora();
            exibLat = alvo[0]; exibLon = alvo[1];
            exibVelKmh = velKmh; exibRumo = rumo;
            ultimoQuadroMs = SystemClock.elapsedRealtime();
            exibicaoPronta = true;
        }

        void copiarExibicaoDe(Aviao antigo) {
            exibicaoPronta = antigo.exibicaoPronta;
            exibLat = antigo.exibLat; exibLon = antigo.exibLon;
            exibVelKmh = antigo.exibVelKmh; exibRumo = antigo.exibRumo;
            ultimoQuadroMs = antigo.ultimoQuadroMs;
            if (!exibicaoPronta) prepararExibicao();
        }

        double rumoExibido() {
            return exibicaoPronta && exibRumo >= 0 ? exibRumo : rumo;
        }

        double[] latLonAgora() { return latLonAgoraEm(new double[2]); }
        private final double[] alvoTmp = new double[2];
        double[] latLonAgoraEm(double[] out) {
            if (!exibicaoPronta) prepararExibicao();
            long agoraMs = SystemClock.elapsedRealtime();
            if (movimentoPausado) {
                ultimoQuadroMs = agoraMs;
                out[0] = exibLat; out[1] = exibLon; return out;
            }
            long dtMs = agoraMs - ultimoQuadroMs;
            if (dtMs <= 0) { out[0] = exibLat; out[1] = exibLon; return out; }
            // Quadro atrasado (app em segundo plano etc.): avança no máximo
            // 1 s de uma vez e a correção suave faz o resto, sem salto.
            if (dtMs > 1000) dtMs = 1000;
            double dt = dtMs / 1000.0;
            ultimoQuadroMs = agoraMs;

            // Velocidade e rumo mostrados também deslizam até os novos
            // valores, sem virada brusca do triângulo.
            double alphaVel = 1 - Math.exp(-dt / 1.5);
            if (velKmh >= 0)
                exibVelKmh = exibVelKmh < 0 ? velKmh
                        : exibVelKmh + (velKmh - exibVelKmh) * alphaVel;
            if (rumo >= 0) {
                if (exibRumo < 0) exibRumo = rumo;
                else {
                    double dif = ((rumo - exibRumo + 540) % 360) - 180;
                    // Teto de giro: avião de verdade não vira o bico
                    // de uma vez. Sem isto, um rumo errado da fonte
                    // fazia o triângulo girar e andar de ré/sideways
                    // até a correção. 12 graus por segundo ainda deixa
                    // curva fechada de avião pequeno acontecer.
                    double passo = dif * alphaVel;
                    double giroMax = exibVelKmh > 500 ? 5.0
                            : exibVelKmh > 250 ? 8.0 : 12.0;
                    double teto = giroMax * dt;
                    if (passo > teto) passo = teto;
                    if (passo < -teto) passo = -teto;
                    exibRumo = (exibRumo + passo + 360) % 360;
                }
            }

            // Anda continuamente entre uma busca e outra.
            if (!solo && exibVelKmh >= 30 && exibRumo >= 0) {
                double km = exibVelKmh / 3600.0 * dt;
                double rad = Math.toRadians(exibRumo);
                exibLat = Math.max(-90, Math.min(90,
                        exibLat + km * Math.cos(rad) / 111.0));
                exibLon = ((exibLon + km * Math.sin(rad)
                        / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(exibLat))))
                        + 540) % 360) - 180;
            }

            // Correção suave até a posição que o dado novo indica: chega
            // perto em ~2 s deslizando, nunca pulando. Só um erro enorme
            // (dado trocado/teletransporte) encaixa direto.
            // Dado velho (avião segurado pela tolerância entre fontes,
            // ou internet caída): sem correção até um alvo congelado,
            // senão o desenho seria puxado pra trás, "de ré". Ele só
            // continua andando pela velocidade e pelo rumo.
            if (posEmMs > 0 && System.currentTimeMillis() - posEmMs > 45000) {
                out[0] = exibLat; out[1] = exibLon; return out;
            }
            double[] alvo = alvoAgoraEm(alvoTmp);
            double erroLatKm = (alvo[0] - exibLat) * 111.0;
            // Diferenca de longitude pelo caminho curto (linha de data).
            double dLonAlvo = ((alvo[1] - exibLon + 540) % 360) - 180;
            double erroLonKm = dLonAlvo * 111.0
                    * Math.max(0.2, Math.cos(Math.toRadians(exibLat)));
            double erroKm = Math.hypot(erroLatKm, erroLonKm);
            if (erroKm > 0.001) {
                double tau = erroKm > 3 ? 1.2 : 2.2;
                double alpha = 1 - Math.exp(-dt / tau);
                double corrNorteKm = erroLatKm * alpha;
                double corrLesteKm = erroLonKm * alpha;
                // Anti-ré da correção (2.25/2.28): o alvo de uma fonte
                // atrasada pode ficar ATRÁS do desenho já avançado.
                // Deslizar até ele fazia o avião andar de ré mesmo
                // com o bico pra frente. Vale em QUALQUER velocidade
                // de voo (antes so >=120 km/h: helicoptero/taxi aereo
                // lento era puxado pra tras). A correcao nunca tem
                // componente pra tras: so lateral/frente.
                if (!solo && exibVelKmh >= 30 && exibRumo >= 0) {
                    double radR = Math.toRadians(exibRumo);
                    double frente = corrLesteKm * Math.sin(radR)
                            + corrNorteKm * Math.cos(radR);
                    double direita = corrLesteKm * Math.cos(radR)
                            - corrNorteKm * Math.sin(radR);
                    if (frente < 0) frente = 0;
                    corrLesteKm = frente * Math.sin(radR)
                            + direita * Math.cos(radR);
                    corrNorteKm = frente * Math.cos(radR)
                            - direita * Math.sin(radR);
                }
                if (erroKm > 25 && solo) {
                    exibLat = alvo[0]; exibLon = alvo[1];
                } else {
                    exibLat = Math.max(-90, Math.min(90,
                            exibLat + corrNorteKm / 111.0));
                    exibLon = ((exibLon + corrLesteKm / (111.0 * Math.max(0.2,
                            Math.cos(Math.toRadians(exibLat)))) + 540) % 360) - 180;
                }
            }
            out[0] = exibLat; out[1] = exibLon; return out;
        }
    }

    static class Aeroporto {
        String nome = "", cidade = "", iata = "", icao = "", pais = "", paisIso = "";
        double lat = Double.NaN, lon = Double.NaN;
    }

    static class CandidatoRota {
        final List<Aeroporto> aeroportos = new ArrayList<>();
        String fonte = "";
    }

    static class RotaCache {
        final List<CandidatoRota> candidatos = new ArrayList<>();
        int estadoSemRota = ROTA_NAO_ACHADA;
        long expiraEm = 0;
        // Texto da rota montado uma vez só: reaplicar o mesmo cache a
        // cada rodada regenerava nome de aeroporto/país na thread da
        // tela (parte do ANR ao trocar de raio com 25 aviões).
        String textoCache = null, detalheCache = null;
        CandidatoRota candidatoCache = null;
    }

    static class RespostaHttp {
        int codigo;
        String corpo = "";
    }

    final List<Aviao> avioes = new ArrayList<>();
    double centroLat = Double.NaN, centroLon = Double.NaN;
    String centroNome = "minha posição";
    boolean temPosicao = false;
    boolean aguardandoPosicao = false;
    LocationListener ouvintePosicao = null;
    int geracaoPosicao = 0; // toque duplo/timeout velho nunca sequestra o centro
    Runnable timeoutPosicao = null;
    String chaveSelecionadoRestaurar = null;
    String textoCampoRestaurar = "";
    int raioKm = 50;
    boolean pausado = false, buscando = false, exemplo = false;
    // Troca de raio/centro durante uma busca: o resultado velho é
    // descartado (geração) e uma busca nova fica pendente, em vez de
    // mostrar avião do raio antigo fora do círculo até o próximo ciclo.
    boolean buscaPendente = false;
    int geracaoBusca = 0;
    // Última busca BOA: é ela que manda no horário/fonte do status.
    // Busca falha nunca avança esse horário nem finge dado novo.
    long ultimaBuscaBoaEm = 0;
    String fonteUltimaBoa = "—";
    int raioUltimaBoa = -1;
    // Falha de fonte gratuita: espera crescente e nova tentativa sozinho,
    // sem martelar. Cada fonte tem sua própria pausa após falhar; a
    // tentativa seguinte alterna para a outra quando ela estiver livre.
    int falhasSeguidas = 0;
    long proximaTentativaEm = 0;
    long ultimaTentativaEm = 0;
    final long[] fonteFalhouEm = new long[3];
    final long[] fonteBoaEm = new long[3];
    int fonteUltimaBoaIdx = -1;
    final ConcurrentHashMap<String,String[]> cacheIdentidade = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String,Long> cacheIdentidadeExpira = new ConcurrentHashMap<>();
    final Set<String> identidadeEmConsulta = Collections.newSetFromMap(new ConcurrentHashMap<String,Boolean>());
    final ConcurrentHashMap<String,String> cacheClima = new ConcurrentHashMap<>();
    final ConcurrentHashMap<String,Long> cacheClimaExpira = new ConcurrentHashMap<>();
    final Set<String> climaEmConsulta = Collections.newSetFromMap(new ConcurrentHashMap<String,Boolean>());
    TextView textoSaudeFontes, textoCeuAgora, tituloFavoritos;
    LinearLayout listaFavoritos;
    Botao btnSalvarFavorito;
    boolean refreshRotaAgendado = false;
    boolean filaRotasAgendada = false;
    Runnable filaRotasRunnable = null;
    Runnable refreshRotaRunnable = null;
    Runnable rolagemSelecaoRunnable = null;
    int proximaFonte = FONTE_OPENSKY; // rotação: próxima a tentar primeiro
    volatile long ultimaChamadaAdsbFiEm = 0; // adsb.fi: no máximo 1 pedido/s
    String ultimoErro = "";
    Aviao selecionado = null;

    // “Girar comigo” (ligado ao abrir na primeira vez): a bússola gira o
    // mapa junto com o corpo, então avião na frente aparece em cima.
    // Desligado no botão, o mapa fica com o Norte pra cima. Só a escolha
    // ligado/desligado fica salva no aparelho; direção e posição, nunca.
    static final String PREFS = "kevin-aviao";
    static final String PREF_GIRAR_COMIGO = "girar_comigo";
    SensorManager sensorManager = null;
    Sensor sensorRotacao = null, sensorMagnetico = null, sensorAcelerometro = null;
    boolean girarComigo = false, bussolaRegistrada = false, temAzimute = false;
    double azimuteSuave = 0; // direção pra onde a pessoa está virada, em graus
    float[] valoresGravidade = null, valoresGeomagneticos = null;
    final SensorEventListener ouvinteBussola = new SensorEventListener() {
        public void onSensorChanged(SensorEvent e) {
          try {
            if (!girarComigo || e == null || e.sensor == null) return;
            float[] matriz = new float[9];
            boolean ok = false;
            if (e.sensor.getType() == Sensor.TYPE_ROTATION_VECTOR) {
                SensorManager.getRotationMatrixFromVector(matriz, e.values);
                ok = true;
            } else if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
                valoresGravidade = e.values.clone();
            } else if (e.sensor.getType() == Sensor.TYPE_MAGNETIC_FIELD) {
                valoresGeomagneticos = e.values.clone();
            }
            if (!ok && valoresGravidade != null && valoresGeomagneticos != null) {
                ok = SensorManager.getRotationMatrix(
                        matriz, null, valoresGravidade, valoresGeomagneticos);
            }
            if (ok) atualizarAzimute(azimuteDaMatriz(matriz));
          } catch (Throwable t) {
            // sensor estranho não derruba o app
          }
        }
        public void onAccuracyChanged(Sensor sensor, int precisao) {}
    };

    TextView status, status2, status3, statusAviso, detalhe, listaTitulo, tituloApp, subtituloApp, rotuloRaio, dicaMapa, comoFunciona, versaoTexto;
    // Painel de informações (2.29): camada por cima da parte de baixo
    // do radar. Radar nao muda de tamanho, tela principal nao rola.
    LinearLayout painelInfo;
    FrameLayout caixaRadarRef;
    ScrollView painelInfoScroll;
    TextView tituloPainel, rotaPainel, resumoPainel, indicadorRole;
    Botao btnFecharPainel;
    SilhuetaView silhuetaPainel;
    boolean painelInfoAberto = false;
    long ultimoScrollPainelMs = -10000;
    FrameLayout molduraPrincipal;
    int insetFundoPx = 0; // barra de navegacao/gestos (2.30)
    // Memória das etiquetas: quem tinha nome continua com prioridade e
    // no mesmo desvio, em vez de piscar/sumir a cada quadro/fonte.
    final java.util.Map<String,Integer> etiquetaDesvio = new java.util.HashMap<>();
    final java.util.Set<String> etiquetasAtivas = new java.util.HashSet<>();
    LinearLayout blocoStatus;
    EditText campoLugar;
    LinearLayout painelMais, sugestoesLugar;
    boolean painelAberto = false, centroEhLugar = false, preenchendoCampo = false;
    String avisoTemporario = ""; // aviso longo inteiro no status (2.32)
    String notaCentroPais = "", notaCentroCapital = ""; boolean notaCentroGrande = false;
    String[] notaPaisNomes = null, notaCapitalNomes = null; // PT/EN/ES, nome sempre no idioma da tela
    int geracaoSugestoes = 0;
    String tagVersaoNova = "";
    Botao btnAtualizar, btnCompartilhar, btnMinhaPosicao, btnIdioma, btnBuscarLugar, btnVersaoNova, btnMais;
    final List<Botao> botoesRaio = new ArrayList<>();
    ScrollView telaPrincipal, scrollPrincipal;
    LinearLayout blocoBuscar;
    // Rolagem: enquanto a pessoa está subindo/descendo a tela, nenhum
    // redesenho de lista/detalhe entra no meio (era o engasgo da 2.14:
    // texto trocando a cada 1 s remontava o layout inteiro da página).
    long ultimoScrollMs = 0;
    boolean ajustandoAncora = false;
    int geracaoSelecao = 0; // só a rolagem da última seleção vale (2.19)
    long rolagemDetalheAteMs = 0;
    // Se o caminho de barras/insets quebrar neste aparelho, desliga e
    // remonta a tela sem ele: abrir simples é melhor que fechar.
    boolean semBarrasSistema = false;
    boolean atualizacaoPendente = false;
    volatile boolean destruido = false;
    String assinaturaFavoritos = null;
    // Executor fechado (app destruído) não pode derrubar a tela.
    boolean executarSeguro(ExecutorService e, Runnable r) {
        return executarSeguro(e, r, null);
    }
    // Com fechamento de falha: se a tarefa de fundo morrer (Error,
    // OOM, JSON absurdo), aoFalhar roda e limpa flag/conjunto que o
    // caminho feliz limparia. Sem isto, buscando ficava true pra
    // sempre e o radar congelava em silencio (auditoria P1-1).
    boolean executarSeguro(ExecutorService e, Runnable r, Runnable aoFalhar) {
        if (destruido || e.isShutdown()) return false;
        try {
            e.execute(() -> {
                try { r.run(); }
                catch (Throwable t) {
                    if (aoFalhar != null) {
                        try { aoFalhar.run(); } catch (Throwable t2) { /* segue */ }
                    }
                }
            });
            return true;
        } catch (RejectedExecutionException ex) { return false; }
    }
    // Volta pra thread da tela guardada (2.23): o app fechava sozinho
    // pra tela inicial logo apos trocar pra 100 km em Miami. Callback
    // de busca/rota/sugestao sem guarda derrubava o processo inteiro;
    // agora um erro de pintura perde so aquela pintura.
    void postSeguro(Runnable r) {
        handler.post(() -> {
            try { r.run(); }
            catch (Throwable t) { /* proxima atualizacao pinta de novo */ }
        });
    }
    View.OnClickListener cliqueSeguro(View.OnClickListener l) {
        return v -> {
            try { l.onClick(v); }
            catch (Throwable t) { /* toque falhou: app continua aberto */ }
        };
    }
    static void limitarCache(Map<?, ?> cache, int teto) {
        if (cache.size() > teto) cache.clear(); // sessão longa não vaza memória
    }
    int idioma = 0; // 0 português, 1 inglês, 2 espanhol
    static final String VERSAO = "2.33";
    String urlVersaoNova = "";
    LinearLayout lista;
    Botao btnMostrarMaisLista;
    // Janela da lista (2.17): com 100+ aviões, montar 100 cartões
    // gigantes numa página só travava a rolagem (ANR no Xiaomi).
    // Renderiza só os mais perto; o resto entra no "mostrar mais".
    static final int CARTOES_POR_JANELA = 36;
    int limiteCartoes = CARTOES_POR_JANELA;
    final Map<String, TextView> cartoesLista = new HashMap<>();
    TextView cartaoVazio = null;
    int tiquesLista = 0;
    MapaView mapa;
    Botao btnPausar, btnBuscarVoo, btnGirar;
    final Handler handler = new Handler(Looper.getMainLooper());
    // Filas com teto (2.28): fila ilimitada acumulava consulta velha
    // e identidade/clima esperavam atras de rota de aviao que ja saiu.
    // AbortPolicy = quem enfileira sabe na hora e limpa seu estado.
    final ExecutorService exec = new ThreadPoolExecutor(1, 1, 0,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(4));
    final ExecutorService rotaExec = new ThreadPoolExecutor(3, 3, 0,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(18));
    final ExecutorService prioridadeExec = new ThreadPoolExecutor(2, 2, 0,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8));
    // Autocompletar tem fila propria: antes dividia a fila das rotas
    // (ate 15 consultas por ciclo) e a sugestao chegava tarde demais,
    // ja descartada porque a pessoa tinha digitado mais letras.
    // Sugestao superada cai fora da fila (a mais nova e a que vale).
    final ExecutorService sugestoesExec = new ThreadPoolExecutor(1, 1, 0,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(4),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    final ConcurrentHashMap<String, RotaCache> cacheRotas = new ConcurrentHashMap<>();
    final Set<String> rotasEmConsulta =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    boolean rolandoAgora() {
        return SystemClock.elapsedRealtime() - ultimoScrollMs < 800;
    }
    // View está (quase) na parte visível da rolagem?
    boolean naTela(View v) {
        try {
            if (v == null || scrollPrincipal == null) return true;
            Rect r = new Rect();
            return v.getLocalVisibleRect(r) && r.height() > 0;
        } catch (Throwable t) {
            return true; // na dúvida, desenha: nunca derruba o app
        }
    }
    final Runnable tiqueDetalhe = new Runnable() {
        public void run() {
          try {
            if (!pausado && temPosicao) {
                if (rolandoAgora()) {
                    // Rolando: não remontar lista/detalhe no meio do
                    // gesto. O dado novo (busca 10 s) continua chegando;
                    // a pintura espera a rolagem parar (~0,8 s).
                    atualizacaoPendente = true;
                } else {
                    // Contagem, lista e mapa contam a mesma história: quem
                    // saiu do raio andando entre buscas sai da lista também,
                    // em vez de continuar contado mas invisível no mapa.
                    // Sincronizar com o raio 1x/s basta (antes: a cada
                    // 250 ms, todos os aviões, na thread da tela).
                    boolean saiu = (tiquesLista == 3) && sincronizarAvioesComRaio();
                    if (saiu || atualizacaoPendente) {
                        atualizacaoPendente = false;
                        desenharLista();
                        atualizarStatus();
                        mostrarDetalhe();
                        if (mapa != null && naTela(mapa)) mapa.invalidate();
                    }
                    // Rolagem parou e radar voltou pra tela: retoma a
                    // animacao ja, sem esperar a proxima busca (10 s).
                    if (mapa != null && naTela(mapa)) mapa.agendarQuadro();
                    // Detalhe e lista 1x/s, só o que está na tela:
                    // cartão fora da vista não precisa trocar texto.
                    if (++tiquesLista >= 4) {
                        tiquesLista = 0;
                        atualizarTextosLista();
                        if (selecionado != null && painelInfoAberto) mostrarDetalhe();
                        if (painelAberto && naTela(painelMais)) atualizarPainelMais();
                    }
                }
            }
          } catch (Throwable t) {
            // Um erro de pintura não pode virar falha contínua:
            // pula este tique e continua no próximo.
          } finally {
            handler.postDelayed(this, 250);
          }
        }
    };
    final Runnable ciclo = new Runnable() {
        public void run() {
            try {
                if (!pausado && !exemplo && temPosicao) buscar();
            } catch (Throwable t) {
                // idem: ciclo de 10 s nunca morre por um erro só
            } finally {
                handler.postDelayed(this, CICLO_BUSCA_MS);
            }
        }
    };
    // Nova tentativa após falha, na hora marcada pela espera crescente.
    final Runnable tentativaAutomatica = new Runnable() {
        public void run() {
            try { if (!pausado && !exemplo && temPosicao) buscarInterno(BUSCA_RETRY); }
            catch (Throwable t) { /* retry falhou: ciclo tenta */ }
        }
    };
    // Pedidos agrupados (troca rápida de raio / trava curta entre
    // tentativas): só o último raio pedido é buscado, uma vez só.
    final Runnable buscaAgrupada = new Runnable() {
        public void run() {
            try { if (!pausado && !exemplo && temPosicao) buscarInterno(BUSCA_FORCAR); }
            catch (Throwable t) { /* busca agrupada falhou: ciclo tenta */ }
        }
    };
    // Pintura agrupada (2.18): troca rápida de raio 25-50-100-150 ida
    // e volta redesenhava lista+detalhe+status a CADA toque, tudo na
    // thread da tela, até o Android declarar ANR. Agora o toque só
    // muda o raio e agenda; só a última pintura roda, uma vez.
    final Runnable pinturaAgrupada = new Runnable() {
        public void run() {
            try {
                desenharLista();
                atualizarStatus();
                mostrarDetalhe();
                if (mapa != null) mapa.invalidate();
            } catch (Throwable t) { /* próxima atualização pinta */ }
        }
    };
    void agendarPintura() {
        // 120 ms de espera: toque rápido ida/volta agrupa numa
        // pintura só (radar e botão já respondem na hora).
        handler.removeCallbacks(pinturaAgrupada);
        handler.postDelayed(pinturaAgrupada, 120);
    }
    void atualizarBotoesRaio() {
        int[] valores = {25, 50, 100, 150};
        for (int i = 0; i < botoesRaio.size() && i < valores.length; i++) {
            Botao b = botoesRaio.get(i);
            boolean ativo = valores[i] == raioKm;
            b.setBackgroundColor(ativo ? Color.parseColor("#047857")
                    : Color.parseColor("#1D4ED8"));
            b.setContentDescription(valores[i] + " km" + (ativo
                    ? tr(" (raio atual)"," (current radius)"," (radio actual)") : ""));
        }
    }

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }
    String tr(String pt, String en, String es) { return idioma == 1 ? en : idioma == 2 ? es : pt; }
    Locale localeIdioma() { return idioma == 1 ? Locale.US : idioma == 2 ? Locale.forLanguageTag("es-ES") : Locale.forLanguageTag("pt-BR"); }
    String codigoIdioma() { return idioma == 1 ? "en" : idioma == 2 ? "es" : "pt-BR"; }
    String nomeCapitalAtual() { return notaCapitalNomes != null ? notaCapitalNomes[idioma] : notaCentroCapital; }
    String nomePaisAtual() { return notaPaisNomes != null ? notaPaisNomes[idioma] : notaCentroPais; }
    // Nome em alfabeto que PT/EN/ES nao leem (japones, russo, arabe...)
    // nao entra na tela: mantem o nome anterior no idioma certo.
    static boolean nomeLegivel(String n) {
        if (n == null || n.trim().isEmpty()) return false;
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if ((c >= 0x0370 && c <= 0x04FF) || (c >= 0x0590 && c <= 0x08FF)
                    || (c >= 0x0900 && c <= 0x097F) || (c >= 0x0E00 && c <= 0x0E7F)
                    || (c >= 0x3040 && c <= 0x30FF) || (c >= 0x3400 && c <= 0x9FFF)
                    || (c >= 0xAC00 && c <= 0xD7AF)) return false;
        }
        return true;
    }
    // "sem nome" interno vira texto no idioma da tela (nada misturado).
    static boolean nomeUtil(String v) {
        return v != null && !v.trim().isEmpty() && !"sem nome".equals(v.trim());
    }
    String nomeVoo(Aviao a) {
        if (nomeUtil(a.voo)) return a.voo;
        if (nomeUtil(a.registro)) return a.registro;
        if (nomeUtil(a.idRegistro)) return a.idRegistro;
        if (nomeUtil(a.tipo)) return a.tipo;
        return tr("sem nome", "unnamed", "sin nombre");
    }
    String centroNomeExibido() {
        return centroEhLugar ? centroNome
                : tr("minha posição", "my position", "mi posición");
    }

    TextView texto(String s, int sp, int cor, boolean negrito) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(cor);
        if (negrito) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }
    TextView linhaStatus(int sp, String cor) {
        TextView t = texto("", sp, Color.parseColor(cor), false);
        t.setSingleLine(true); t.setMaxLines(1);
        t.setMinHeight(dp(22)); // respiro real: fonte grande não sobrepõe
        t.setIncludeFontPadding(true);
        t.setLineSpacing(dp(2), 1.0f);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }
    // Botao proprio (TextView clicavel): o Button do tema Material
    // desenhava retangulo azul SEM texto na foto de tela do Linux e
    // quadradao no aparelho. Este desenha sempre, arredondado, com
    // toque visivel (ripple) e papel de botao pra acessibilidade.
    class Botao extends TextView {
        Botao() {
            super(MainActivity.this);
            setClickable(true); setFocusable(true);
            setGravity(Gravity.CENTER);
        }
        @Override public void setBackgroundColor(int cor) {
            android.graphics.drawable.GradientDrawable fundo =
                    new android.graphics.drawable.GradientDrawable();
            fundo.setColor(cor);
            fundo.setCornerRadius(dp(10));
            android.graphics.drawable.RippleDrawable toque =
                    new android.graphics.drawable.RippleDrawable(
                            android.content.res.ColorStateList.valueOf(
                                    Color.parseColor("#66FFFFFF")), fundo, null);
            setBackground(toque);
        }
        @Override public CharSequence getAccessibilityClassName() {
            return "android.widget.Button";
        }
    }
    Botao botao(String s, View.OnClickListener l) {
        Botao b = new Botao();
        b.setText(s);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor("#1D4ED8"));
        b.setOnClickListener(cliqueSeguro(l));
        // Padrao igual em PT/EN/ES: sem a largura minima padrao do Android
        // (era ela que espremia o ultimo botao e quebrava o texto em pe),
        // sempre 1 linha e a fonte encolhe sozinha ate caber na largura dada.
        b.setMaxLines(1);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(dp(44)); b.setMinimumHeight(dp(44));
        // SEM autosize: com ele o texto do botao sumia na foto de
        // tela (e e risco em aparelho com fonte diferente). Fonte
        // fixa 13sp + reticencias: padrao igual nas 3 linguas.
        // DIP, nao SP: fonte gigante do sistema nao pode quebrar
        // o padrao dos botoes (status/lista continuam escalando).
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setIncludeFontPadding(true);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(44));
        p.setMargins(dp(2), dp(2), dp(2), dp(2));
        b.setLayoutParams(p);
        b.setPadding(dp(2), dp(4), dp(2), dp(4));
        return b;
    }
    // Botao com largura por peso: todos da linha ficam do mesmo tamanho,
    // nao importa o tamanho do texto em cada lingua.
    void padrao(Botao b, float peso) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(44), peso);
        p.setMargins(dp(2), dp(2), dp(2), dp(2));
        b.setLayoutParams(p);
    }
    LinearLayout linhaIgual(Botao... bs) {
        LinearLayout l = linha();
        for (Botao b : bs) { padrao(b, 1f); l.addView(b); }
        return l;
    }
    void setTextoSeMudou(TextView t, String s) {
        if (t != null && !s.equals(t.getText().toString())) t.setText(s);
    }
    LinearLayout linha() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 2.33: Girar comigo volta LIGADO ao reabrir (desligar manual
        // vale so na sessao); recriacao do Android mantem a escolha.
        girarComigo = b == null || b.getBoolean("girar_sessao", true);
        try {
            idioma = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("idioma", 0);
        } catch (Throwable t) { idioma = 0; }
        if (idioma < 0 || idioma > 2) idioma = 0;
        restaurarEstado(b);
        try {
            abrirTela();
        } catch (Throwable t) {
            // 2.15 fechou ao abrir no Xiaomi (falhas contínuas). Se o
            // caminho novo de barras/insets for o culpado, remonta sem
            // ele; se ainda falhar, mostra tela simples em vez de fechar.
            semBarrasSistema = true;
            try {
                abrirTela();
            } catch (Throwable t2) {
                try {
                    TextView simples = texto("✈️ Kevin Avião " + VERSAO
                            + "\n\n" + tr("Não consegui montar a tela agora. Feche e abra de novo.",
                                    "Could not build the screen now. Close and reopen.",
                                    "No pude montar la pantalla ahora. Cierra y abre de nuevo."),
                            18, Color.WHITE, false);
                    simples.setPadding(dp(20), dp(40), dp(20), dp(20));
                    simples.setBackgroundColor(Color.parseColor("#081426"));
                    setContentView(simples);
                } catch (Throwable t3) {
                    // nem a tela simples: deixa o sistema decidir
                }
            }
        }
    }

    // Estado (2.23): recriacao do Android (fonte, tema, memoria)
    // voltava pra "sem posicao" e parecia que o app tinha fechado.
    // Centro buscado + raio sobrevivem; posicao propria NUNCA salva.
    void salvarLugarAtual() {
        try {
            android.content.SharedPreferences.Editor e =
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit();
            e.putInt("raio_km", raioKm);
            if (centroEhLugar && temPosicao
                    && Double.isFinite(centroLat) && Double.isFinite(centroLon)) {
                e.putString("lugar_nome", centroNome);
                e.putString("lugar_lat", String.valueOf(centroLat));
                e.putString("lugar_lon", String.valueOf(centroLon));
            } else {
                e.remove("lugar_nome"); e.remove("lugar_lat"); e.remove("lugar_lon");
            }
            e.apply();
        } catch (Throwable t) { /* salvar e bonus, nunca derruba */ }
    }
    static boolean centroValido(double la, double lo) {
        return Double.isFinite(la) && Double.isFinite(lo)
                && la >= -90 && la <= 90 && lo >= -180 && lo <= 180;
    }
    void restaurarEstado(Bundle b) {
        try {
            boolean restaurouDoBundle = false;
            if (b != null) {
                // Painel/notas/selecao voltam mesmo sem lugar buscado.
                painelAberto = b.getBoolean("painel_aberto", false);
                limiteCartoes = Math.max(CARTOES_POR_JANELA,
                        b.getInt("limite_cartoes", CARTOES_POR_JANELA));
                chaveSelecionadoRestaurar = b.getString("selecionado_chave", null);
                textoCampoRestaurar = b.getString("campo_texto", "");
                if (textoCampoRestaurar == null) textoCampoRestaurar = "";
                String[] pais = new String[3], cap = new String[3];
                boolean temNota = false;
                for (int i = 0; i < 3; i++) {
                    pais[i] = b.getString("nota_pais_" + i, "");
                    cap[i] = b.getString("nota_capital_" + i, "");
                    if (cap[i] != null && !cap[i].isEmpty()) temNota = true;
                }
                if (temNota) { notaPaisNomes = pais; notaCapitalNomes = cap; }
                notaCentroGrande = b.getBoolean("nota_grande", false);
            }
            if (b != null && b.getBoolean("tem_posicao", false)
                    && b.getBoolean("centro_lugar", false)) {
                double la = b.getDouble("centro_lat", Double.NaN);
                double lo = b.getDouble("centro_lon", Double.NaN);
                String nome = b.getString("centro_nome", "");
                raioKm = b.getInt("raio_km", 50);
                if (centroValido(la, lo) && nome != null && !nome.isEmpty()) {
                    centroLat = la; centroLon = lo; centroNome = nome;
                    temPosicao = true; centroEhLugar = true;
                    restaurouDoBundle = true;
                }
            }
            if (!restaurouDoBundle) {
                // Bundle invalido/ausente cai pras preferencias salvas.
                android.content.SharedPreferences pr =
                        getSharedPreferences(PREFS, MODE_PRIVATE);
                raioKm = pr.getInt("raio_km", 50);
                // 2.33: abertura nova nao volta pro ultimo lugar buscado.
                String nome = b == null ? "" : pr.getString("lugar_nome", "");
                String la = pr.getString("lugar_lat", "");
                String lo = pr.getString("lugar_lon", "");
                if (nome != null && !nome.isEmpty()
                        && la != null && !la.isEmpty() && lo != null && !lo.isEmpty()) {
                    double pla = Double.parseDouble(la);
                    double plo = Double.parseDouble(lo);
                    if (centroValido(pla, plo)) {
                        centroLat = pla; centroLon = plo;
                        centroNome = nome;
                        temPosicao = true; centroEhLugar = true;
                    }
                }
            }
            if (centroNome == null || centroNome.isEmpty())
                centroNome = "minha posição"; // nunca nulo no desenho
            if (raioKm != 25 && raioKm != 50 && raioKm != 100 && raioKm != 150)
                raioKm = 50;
        } catch (Throwable t) {
            temPosicao = false; centroEhLugar = false; raioKm = 50;
            if (centroNome == null || centroNome.isEmpty())
                centroNome = "minha posição";
        }
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        try {
            out.putBoolean("tem_posicao", temPosicao);
            out.putBoolean("centro_lugar", centroEhLugar);
            out.putDouble("centro_lat", centroLat);
            out.putDouble("centro_lon", centroLon);
            out.putString("centro_nome", centroNome);
            out.putInt("raio_km", raioKm);
            out.putBoolean("painel_aberto", painelAberto);
            out.putBoolean("girar_sessao", girarComigo);
            out.putInt("limite_cartoes", limiteCartoes);
            out.putString("selecionado_chave",
                    selecionado != null ? selecionado.chave() : chaveSelecionadoRestaurar);
            out.putString("campo_texto",
                    campoLugar == null ? textoCampoRestaurar
                            : campoLugar.getText().toString());
            out.putBoolean("nota_grande", notaCentroGrande);
            for (int i = 0; i < 3; i++) {
                out.putString("nota_pais_" + i,
                        notaPaisNomes == null ? "" : notaPaisNomes[i]);
                out.putString("nota_capital_" + i,
                        notaCapitalNomes == null ? "" : notaCapitalNomes[i]);
            }
        } catch (Throwable t) { /* segue sem estado */ }
    }

    void abrirTela() {
        montarTela();
        if (girarComigo) ligarGirarComigo(false);
        atualizarBotaoGirar();
        aplicarIdioma();
        desenharLista();
        if (mapa != null) mapa.invalidate();
        if (temPosicao) {
            atualizarStatus();
            buscarInterno(BUSCA_FORCAR);
        } else if (temPermissaoLocalizacao()) {
            minhaPosicao(); // 2.33: abre direto na posicao da pessoa
        } else pedirLocalizacao(tr("Toque em 📍 Minha posição para começar a ver os aviões perto de você.",
                "Tap 📍 My position to start seeing planes near you.",
                "Toca 📍 Mi posición para ver los aviones cerca de ti."));
        verificarVersaoNova();
        handler.removeCallbacks(ciclo);
        handler.removeCallbacks(tiqueDetalhe);
        handler.postDelayed(ciclo, CICLO_BUSCA_MS);
        handler.postDelayed(tiqueDetalhe, 250);
    }

    @Override public void onConfigurationChanged(Configuration nova) {
        super.onConfigurationChanged(nova);
      try {
        // Tela travada em pé; remonta mantendo aviões, seleção e idioma.
        String textoCampo = campoLugar == null ? "" : campoLugar.getText().toString();
        montarTela();
        if (!textoCampo.isEmpty()) {
            preenchendoCampo = true;
            campoLugar.setText(textoCampo);
            preenchendoCampo = false;
        }
        aplicarIdioma();
        desenharLista();
        mostrarDetalhe();
        atualizarStatus();
        if (mapa != null) mapa.invalidate();
      } catch (Throwable t) {
        semBarrasSistema = true;
        try { montarTela(); aplicarIdioma(); desenharLista(); }
        catch (Throwable t2) { /* mantém a tela que já estava */ }
      }
    }

    // Barra branca embaixo (e título sob a barra de status): Android 15
    // força tela cheia atrás das barras do sistema. Sem tratar, a barra
    // de navegação vem branca/translúcida sobre o conteúdo escuro.
    // Correção: fundo da janela escuro, barras escuras sem contraste
    // forçado e respiro (insets) no topo/fundo do conteúdo.
    void aplicarBarrasSistema(ScrollView scroll, LinearLayout raiz) {
        // Defensivo (2.16): cada passo isolado. Se qualquer chamada de
        // barra/insets falhar neste aparelho, o resto da tela abre igual
        // — barra branca é chata, app fechando é pior.
        if (semBarrasSistema || scroll == null || raiz == null) return;
        final int fundo = Color.parseColor("#081426");
        try {
            Window janela = getWindow();
            if (janela == null) return;
            try { janela.setBackgroundDrawable(new ColorDrawable(fundo)); }
            catch (Throwable t) { /* segue */ }
            try { janela.setStatusBarColor(fundo); } catch (Throwable t) { /* segue */ }
            try { janela.setNavigationBarColor(fundo); } catch (Throwable t) { /* segue */ }
            if (Build.VERSION.SDK_INT >= 29) {
                try { janela.setStatusBarContrastEnforced(false); }
                catch (Throwable t) { /* segue */ }
                try { janela.setNavigationBarContrastEnforced(false); }
                catch (Throwable t) { /* segue */ }
            }
            if (Build.VERSION.SDK_INT >= 30) {
                try { janela.setDecorFitsSystemWindows(false); }
                catch (Throwable t) { /* segue sem tela cheia forçada */ }
                try {
                    WindowInsetsController controle = janela.getInsetsController();
                    if (controle != null) controle.setSystemBarsAppearance(0,
                            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                } catch (Throwable t) { /* segue */ }
            } else {
                try {
                    View decor = janela.getDecorView();
                    if (decor != null) decor.setSystemUiVisibility(
                            decor.getSystemUiVisibility()
                            & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                            & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
                } catch (Throwable t) { /* segue */ }
            }
        } catch (Throwable t) {
            return; // sem barras tratadas, mas com tela
        }
        try {
            scroll.setOnApplyWindowInsetsListener((v, insets) -> {
                try {
                    if (insets == null) return insets;
                    int topo, fundoInset;
                    if (Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets barras =
                                insets.getInsets(WindowInsets.Type.systemBars());
                        topo = barras == null ? 0 : barras.top;
                        fundoInset = barras == null ? 0 : barras.bottom;
                        // Teclado (2.23): com tela cheia forcada o
                        // adjustResize nao encolhe mais a janela; sem
                        // o respiro do IME o teclado fica POR CIMA das
                        // sugestoes de Miami (texto sobreposto no video).
                        android.graphics.Insets teclado =
                                insets.getInsets(WindowInsets.Type.ime());
                        if (teclado != null)
                            fundoInset = Math.max(fundoInset, teclado.bottom);
                    } else {
                        topo = insets.getSystemWindowInsetTop();
                        fundoInset = insets.getSystemWindowInsetBottom();
                    }
                    if (topo < 0) topo = 0;
                    if (fundoInset < 0) fundoInset = 0;
                    // Respiro nas BARRAS fica no ScrollView (2.19):
                    // com clipToPadding, o conteúdo rolando é cortado
                    // antes da barra de status/navegação, em vez de
                    // passar por baixo dos botões do Android (texto
                    // sobreposto no vídeo). Raiz mantém respiro fixo.
                    // 2.30: no aparelho real o Fechar ficou atras
                    // dos botoes do Android. Insets reais mandam, mas
                    // com piso de seguranca: mesmo se o aparelho
                    // reportar inset pequeno/zero, nada util fica
                    // atras da barra de navegacao.
                    insetFundoPx = fundoInset;
                    int fundoSeguro = Math.max(fundoInset, dp(72));
                    if (scroll.getPaddingTop() != topo
                            || scroll.getPaddingBottom() != fundoSeguro)
                        scroll.setPadding(0, topo, 0, fundoSeguro);
                    atualizarMargemPainelInfo();
                    if (raiz.getPaddingTop() != dp(10)
                            || raiz.getPaddingBottom() != dp(14)
                            || raiz.getPaddingLeft() != dp(12)
                            || raiz.getPaddingRight() != dp(12))
                        raiz.setPadding(dp(12), dp(10), dp(12), dp(14));
                } catch (Throwable t) {
                    // insets estranhos: mantém o respiro padrão da tela
                }
                // Consome: filho não precisa reaplicar e não redispara.
                try { return WindowInsets.CONSUMED; }
                catch (Throwable t) { return insets; }
            });
        } catch (Throwable t) {
            // sem listener de insets, tela abre com respiro padrão
        }
    }

    // Monta a tela em pé (travada): radar limpo, buscar lugar escondido
    // atrás do botão "Mais".
    void montarTela() {
        cartoesLista.clear();
        cartaoVazio = null;
        assinaturaFavoritos = null;
        botoesRaio.clear();

        tituloApp = texto("✈️ Kevin Avião", 22, Color.WHITE, true);
        tituloApp.setSingleLine(true); tituloApp.setMaxLines(1);
        tituloApp.setAutoSizeTextTypeUniformWithConfiguration(15, 22, 1, TypedValue.COMPLEX_UNIT_SP);
        tituloApp.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnIdioma = botao("🇧🇷 PT", v -> trocarIdioma());
        { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(84), dp(44));
          p.setMargins(dp(2), dp(2), dp(2), dp(2)); btnIdioma.setLayoutParams(p); }
        LinearLayout linhaTitulo = linha();
        linhaTitulo.addView(tituloApp); linhaTitulo.addView(btnIdioma);
        subtituloApp = texto("", 13, Color.parseColor("#93C5FD"), false);
        // Ate 2 linhas: 1 linha fixa cortava com … em fonte >=1.15.
        subtituloApp.setMinLines(1);
        subtituloApp.setMaxLines(2);
        subtituloApp.setMinHeight(dp(22));
        subtituloApp.setIncludeFontPadding(true);
        subtituloApp.setLineSpacing(dp(2), 1.0f);
        subtituloApp.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btnVersaoNova = botao("", v -> abrirVersaoNova());
        btnVersaoNova.setVisibility(tagVersaoNova.isEmpty() ? View.GONE : View.VISIBLE);
        btnVersaoNova.setBackgroundColor(Color.parseColor("#047857"));
        // Largura cheia de verdade: padrao() da largura 0 com peso
        // horizontal, mas este botao entra direto na raiz VERTICAL,
        // onde peso vale pra altura -> largura zero, invisivel.
        { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
          p.setMargins(dp(2), dp(2), dp(2), dp(2));
          btnVersaoNova.setLayoutParams(p); }

        // Status em 3 linhas CURTAS de 1 linha só (2.19): antes era
        // 1 texto de 4 linhas fixas, mas as frases quebravam em 5
        // linhas ("10 s"/"novo…" órfãos cortados) e a quebra mudava
        // a cada atualização = tremida + texto sobreposto no vídeo.
        // Cada linha agora cabe sem quebrar (corta com … se o lugar
        // for gigante); aviso longo vai pra linha própria abaixo.
        blocoStatus = new LinearLayout(this);
        blocoStatus.setOrientation(LinearLayout.VERTICAL);
        blocoStatus.setPadding(0, dp(4), 0, dp(2));
        status = linhaStatus(13, "#E2E8F0");
        status2 = linhaStatus(13, "#CBD5E1");
        status3 = linhaStatus(13, "#CBD5E1");
        statusAviso = texto("", 13, Color.parseColor("#FDE68A"), false);
        statusAviso.setMaxLines(6);
        statusAviso.setIncludeFontPadding(true);
        statusAviso.setLineSpacing(dp(3), 1.0f);
        statusAviso.setEllipsize(android.text.TextUtils.TruncateAt.END);
        // Altura reservada (2.23): aviso aparecendo ao trocar de raio
        // empurrava botoes/radar e o texto parecia sobreposto. Slot
        // fixo de 2 linhas; vazio fica invisivel mas ocupa o lugar.
        statusAviso.setMinHeight(dp(46)); // slot de 2 linhas (2.32)
        statusAviso.setVisibility(View.INVISIBLE);
        blocoStatus.addView(status);
        blocoStatus.addView(status2);
        blocoStatus.addView(status3);
        blocoStatus.addView(statusAviso);

        btnAtualizar = botao("🔄 Atualizar", v -> { exemplo = false; if (temPosicao) buscarInterno(BUSCA_MANUAL); else minhaPosicao(); });
        btnPausar = botao("⏸ Pausar", v -> {
            pausado = !pausado;
            Aviao.movimentoPausado = pausado;
            if (pausado) desregistrarBussola();
            else if (girarComigo) registrarBussola();
            btnPausar.setText(pausado ? tr("▶ Continuar","▶ Resume","▶ Seguir") : tr("⏸ Pausar","⏸ Pause","⏸ Pausar"));
            atualizarStatus();
            mapa.invalidate();
        });
        btnCompartilhar = botao("📤 Enviar", v -> compartilhar());
        btnMais = botao("⚙️ Mais", v -> {
            painelAberto = !painelAberto;
            painelMais.setVisibility(painelAberto ? View.VISIBLE : View.GONE);
            if (painelAberto) limparCampoBusca(); // sem texto velho (2.32)
            aplicarIdioma();
            if (painelAberto) atualizarPainelMais();
        });

        rotuloRaio = texto("Raio de busca:", 14, Color.parseColor("#93C5FD"), true);
        LinearLayout blocoRaio = new LinearLayout(this);
        blocoRaio.setOrientation(LinearLayout.VERTICAL);
        Botao[] raios = new Botao[4];
        int iRaio = 0;
        for (int r : new int[]{25, 50, 100, 150}) {
            final int rr = r;
            Botao br = botao(r + " km", v -> trocarRaio(rr)); botoesRaio.add(br); raios[iRaio++] = br;
        }
        blocoRaio.addView(linhaIgual(raios[0], raios[1], raios[2], raios[3]));
        atualizarBotoesRaio();
        btnMinhaPosicao = botao("📍 Minha posição", v -> minhaPosicao());
        btnGirar = botao("🧭 Girar comigo: desligado", v -> alternarGirarComigo());
        LinearLayout blocoPosicao = new LinearLayout(this);
        blocoPosicao.setOrientation(LinearLayout.VERTICAL);
        LinearLayout l3 = linha();
        padrao(btnMinhaPosicao, 1f); padrao(btnGirar, 1.35f);
        l3.addView(btnMinhaPosicao); l3.addView(btnGirar);
        blocoPosicao.addView(l3);

        // Painel escondido: buscar lugar com sugestões.
        painelMais = new LinearLayout(this);
        painelMais.setOrientation(LinearLayout.VERTICAL);
        painelMais.setVisibility(painelAberto ? View.VISIBLE : View.GONE);
        LinearLayout linhaLugar = linha();
        campoLugar = new EditText(this);
        campoLugar.setSingleLine(true);
        campoLugar.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        campoLugar.setOnEditorActionListener((v, acao, ev) -> {
            if (acao == EditorInfo.IME_ACTION_SEARCH) { buscarLugar(); return true; }
            return false;
        });
        campoLugar.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        campoLugar.setHorizontallyScrolling(false);
        campoLugar.setTextColor(Color.WHITE);
        campoLugar.setHintTextColor(Color.parseColor("#94A3B8"));
        campoLugar.setPadding(dp(14), 0, dp(10), 0);
        campoLugar.setOnFocusChangeListener((v, foco) -> {
            if (foco) campoLugar.post(() -> { campoLugar.scrollTo(0, 0); });
        });
        { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(44), 1.5f);
          p.setMargins(dp(2), dp(2), dp(2), dp(2)); campoLugar.setLayoutParams(p); }
        campoLugar.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence c, int a, int b, int d) {}
            public void onTextChanged(CharSequence c, int a, int b, int d) {}
            public void afterTextChanged(Editable e) {
                if (preenchendoCampo) return;
                String q = e.toString().trim();
                geracaoSugestoes++;
                handler.removeCallbacks(buscaSugestoesAgrupada);
                if (q.length() < 3) { limparSugestoes(); return; }
                mostrarBuscandoLugar();
                handler.postDelayed(buscaSugestoesAgrupada, 700);
            }
        });
        if (textoCampoRestaurar != null && !textoCampoRestaurar.isEmpty()) {
            preenchendoCampo = true;
            campoLugar.setText(textoCampoRestaurar);
            preenchendoCampo = false;
        }
        linhaLugar.addView(campoLugar);
        btnBuscarLugar = botao("🔎 Buscar lugar", v -> buscarLugar());
        padrao(btnBuscarLugar, 1f);
        linhaLugar.addView(btnBuscarLugar);
        painelMais.addView(linhaLugar);
        sugestoesLugar = new LinearLayout(this);
        sugestoesLugar.setOrientation(LinearLayout.VERTICAL);
        painelMais.addView(sugestoesLugar);
        btnSalvarFavorito = botao("", v -> salvarFavorito());
        padrao(btnSalvarFavorito, 1f);
        LinearLayout linhaFav = linha(); linhaFav.addView(btnSalvarFavorito);
        painelMais.addView(linhaFav);
        tituloFavoritos = texto("", 15, Color.WHITE, true);
        painelMais.addView(tituloFavoritos);
        listaFavoritos = new LinearLayout(this);
        listaFavoritos.setOrientation(LinearLayout.VERTICAL);
        painelMais.addView(listaFavoritos);
        textoCeuAgora = texto("", 14, Color.parseColor("#E2E8F0"), false);
        textoCeuAgora.setPadding(0, dp(8), 0, dp(4));
        painelMais.addView(textoCeuAgora);
        textoSaudeFontes = texto("", 14, Color.parseColor("#94A3B8"), false);
        textoSaudeFontes.setPadding(0, dp(4), 0, dp(8));
        painelMais.addView(textoSaudeFontes);

        mapa = new MapaView();
        dicaMapa = texto("", 12, Color.parseColor("#94A3B8"), false);
        detalhe = texto("", 15, Color.parseColor("#E2E8F0"), false);
        detalhe.setPadding(0, dp(6), 0, dp(6));
        detalhe.setIncludeFontPadding(true);
        detalhe.setLineSpacing(dp(3), 1.05f);
        btnBuscarVoo = botao("🔎 Buscar voo na internet", v -> buscarVooNaInternet());
        btnBuscarVoo.setVisibility(View.GONE);
        blocoBuscar = new LinearLayout(this);
        blocoBuscar.setOrientation(LinearLayout.VERTICAL);
        blocoBuscar.addView(linhaIgual(btnBuscarVoo));
        listaTitulo = texto("Aviões por perto", 18, Color.WHITE, true);
        listaTitulo.setPadding(0, dp(8), 0, dp(4));
        lista = new LinearLayout(this);
        lista.setOrientation(LinearLayout.VERTICAL);
        btnMostrarMaisLista = botao("", v -> {
            limiteCartoes += CARTOES_POR_JANELA;
            desenharLista();
            prepararRotas();
        });
        btnMostrarMaisLista.setVisibility(View.GONE);
        comoFunciona = texto("", 13, Color.parseColor("#CBD5E1"), false);
        versaoTexto = texto("\nKevin Avião " + VERSAO, 12, Color.parseColor("#64748B"), false);

            ScrollView scroll = new ScrollView(this);
            telaPrincipal = scroll; scrollPrincipal = scroll;
            scroll.setBackgroundColor(Color.parseColor("#081426"));
            scroll.setFillViewport(true);
            scroll.setClipToPadding(true); // conteúdo não passa sob as barras
            scroll.setPadding(0, 0, 0, dp(72)); // piso 2.30 ate insets chegarem
            // Marca o gesto de rolagem: redesenho espera parar.
            // Ajuste de âncora (compensação anti-pulo) não conta.
            scroll.setOnScrollChangeListener((v, x, y, xAnt, yAnt) -> {
                if (!ajustandoAncora && y != yAnt)
                    ultimoScrollMs = SystemClock.elapsedRealtime();
            });
            LinearLayout raiz = new LinearLayout(this);
            raiz.setOrientation(LinearLayout.VERTICAL);
            raiz.setBackgroundColor(Color.parseColor("#081426"));
            raiz.setPadding(dp(12), dp(10), dp(12), dp(14));
            scroll.addView(raiz);
            aplicarBarrasSistema(scroll, raiz);
            raiz.addView(linhaTitulo);
            raiz.addView(subtituloApp);
            raiz.addView(btnVersaoNova);
            raiz.addView(blocoStatus);
            raiz.addView(linhaIgual(btnAtualizar, btnPausar, btnCompartilhar, btnMais));
            raiz.addView(blocoRaio); // sem rótulo: "25 km" já diz
            raiz.addView(blocoPosicao);
            raiz.addView(painelMais);
            int larguraDp = getResources().getDisplayMetrics().widthPixels
                    / Math.max(1, (int) getResources().getDisplayMetrics().density);
            int alturaMapa = Math.max(300, Math.min(430, larguraDp - 28));
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(alturaMapa));
            mp.setMargins(0, dp(10), 0, dp(6));
            mapa.setLayoutParams(new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            // 2.32: painel ocupa EXATAMENTE a area do radar (visual
            // aprovado), sem pedaco do circulo sobrando em cima.
            FrameLayout caixaRadar = new FrameLayout(this);
            caixaRadar.setLayoutParams(mp);
            caixaRadar.addView(mapa);
            raiz.addView(caixaRadar);
            caixaRadarRef = caixaRadar;
            raiz.addView(dicaMapa);
            raiz.addView(listaTitulo);
            raiz.addView(lista);
            raiz.addView(linhaIgual(btnMostrarMaisLista));
            raiz.addView(comoFunciona);
            raiz.addView(versaoTexto);
            // Painel por cima (2.29): FrameLayout com a tela principal
            // embaixo e o painel ancorado no fundo, cobrindo a parte de
            // baixo do radar/lista sem mudar tamanho de nada.
            FrameLayout moldura = new FrameLayout(this);
            molduraPrincipal = moldura;
            moldura.setBackgroundColor(Color.parseColor("#081426"));
            moldura.addView(scroll, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            montarPainelInfo(caixaRadarRef);
            setContentView(moldura);
            // Insets depois que a tela assentar, e guardado: pedir na
            // hora, ainda montando, é caminho novo da 2.15.
            scroll.post(() -> {
                try { scroll.requestApplyInsets(); if (molduraPrincipal != null) molduraPrincipal.requestApplyInsets(); }
                catch (Throwable t) { /* respiro padrão fica */ }
            });
        atualizarBotaoGirar();
    }
    // Painel de informações (2.29), desenho aprovado:
    // barrinha no topo, conteúdo rolando por dentro com barra lateral,
    // texto "Role pra ver..." que some no fim e Fechar fixo no fim.
    // Fechar só fecha o painel; o avião continua selecionado.
    void montarPainelInfo(FrameLayout moldura) {
        painelInfo = new LinearLayout(this);
        painelInfo.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable fundoPainel = new GradientDrawable();
        fundoPainel.setColor(Color.parseColor("#12223A"));
        fundoPainel.setCornerRadius(dp(18));
        fundoPainel.setStroke(dp(1), Color.parseColor("#3B82F6"));
        painelInfo.setBackground(fundoPainel);
        painelInfo.setPadding(dp(14), dp(8), dp(14), dp(10));
        painelInfo.setVisibility(painelInfoAberto && selecionado != null
                ? View.VISIBLE : View.GONE);
        // 2.33: qualquer gesto comecando no painel fica no painel.
        painelInfo.setOnTouchListener((v, ev) -> {
            android.view.ViewParent pai = v.getParent();
            while (pai != null) {
                pai.requestDisallowInterceptTouchEvent(true);
                pai = pai.getParent();
            }
            return false;
        });
        // Barrinha de arrastar (indicativo visual de painel rolável)
        View barrinha = new View(this);
        GradientDrawable fundoBarrinha = new GradientDrawable();
        fundoBarrinha.setColor(Color.parseColor("#7FB3E8"));
        fundoBarrinha.setCornerRadius(dp(4));
        barrinha.setBackground(fundoBarrinha);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(56), dp(6));
        bp.gravity = Gravity.CENTER_HORIZONTAL;
        bp.setMargins(0, dp(2), 0, dp(8));
        barrinha.setLayoutParams(bp);
        painelInfo.addView(barrinha);

        tituloPainel = texto("", 19, Color.WHITE, true);
        tituloPainel.setMaxLines(4); // rota/titulo inteiros, sem reticencias (2.32)
        rotaPainel = texto("", 15, Color.parseColor("#93C5FD"), false);
        rotaPainel.setMaxLines(5); // rota inteira, sem reticencias (2.32)

        painelInfoScroll = new ScrollView(this);
        painelInfoScroll.setFillViewport(false);
        painelInfoScroll.setNestedScrollingEnabled(true);
        // 2.33: gesto dentro do painel rola SO o painel; a pagina
        // inteira nao pode roubar o arrasto (video do Xiaomi).
        painelInfoScroll.setOnTouchListener((v, ev) -> {
            android.view.ViewParent pai = v.getParent();
            while (pai != null) {
                pai.requestDisallowInterceptTouchEvent(true);
                pai = pai.getParent();
            }
            return false;
        });
        painelInfoScroll.setVerticalScrollBarEnabled(true);
        painelInfoScroll.setScrollbarFadingEnabled(false);
        painelInfoScroll.setOnScrollChangeListener((v, x, y, xAnt, yAnt) -> {
            if (Math.abs(y - yAnt) > 2 && y > 0)
                ultimoScrollPainelMs = SystemClock.elapsedRealtime();
            atualizarIndicadorRole();
        });
        LinearLayout conteudo = new LinearLayout(this);
        conteudo.setOrientation(LinearLayout.VERTICAL);
        conteudo.setPadding(0, 0, dp(10), dp(56)); // barra lateral + fim livre do aviso de rolagem
        conteudo.addView(tituloPainel);
        conteudo.addView(rotaPainel);
        LinearLayout linhaSilhueta = new LinearLayout(this);
        linhaSilhueta.setOrientation(LinearLayout.HORIZONTAL);
        linhaSilhueta.setGravity(Gravity.CENTER_VERTICAL);
        silhuetaPainel = new SilhuetaView();
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(84), dp(84));
        sp.setMargins(0, dp(4), dp(10), dp(4));
        silhuetaPainel.setLayoutParams(sp);
        resumoPainel = texto("", 15, Color.parseColor("#E2E8F0"), false);
        resumoPainel.setLineSpacing(dp(3), 1.05f);
        resumoPainel.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        linhaSilhueta.addView(silhuetaPainel);
        linhaSilhueta.addView(resumoPainel);
        conteudo.addView(linhaSilhueta);
        conteudo.addView(detalhe);
        conteudo.addView(blocoBuscar);
        painelInfoScroll.addView(conteudo);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        painelInfo.addView(painelInfoScroll, scrollParams);

        indicadorRole = texto("", 14, Color.parseColor("#7FB3E8"), true);
        indicadorRole.setGravity(Gravity.CENTER);
        indicadorRole.setPadding(0, dp(4), 0, dp(4));
        indicadorRole.setMinHeight(dp(30));
        indicadorRole.setBackgroundColor(Color.parseColor("#12223A")); // espaco reservado: nunca sobrepoe conteudo
        painelInfo.addView(indicadorRole);
        btnFecharPainel = botao("", v -> fecharPainelInfo());
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        fp.setMargins(dp(2), dp(2), dp(2), dp(2));
        btnFecharPainel.setLayoutParams(fp);
        painelInfo.addView(btnFecharPainel);

        // 2.32: painel = area exata do radar, inteiro por cima dele.
        // Fechar fica dentro da caixa, acima da barra de navegacao
        // porque a caixa do radar ja termina acima dela.
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT);
        moldura.addView(painelInfo, pp);
    }
    int margemFundoPainelInfo() {
        return Math.max(insetFundoPx + dp(12), dp(72));
    }
    void atualizarMargemPainelInfo() {
        // 2.32: painel mora na caixa do radar (que ja termina acima
        // da barra de navegacao): margem de fundo zerada, senao
        // encolhia o painel e sobrava radar.
        try {
            if (painelInfo == null) return;
            android.view.ViewGroup.LayoutParams lp = painelInfo.getLayoutParams();
            if (lp instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams pp = (FrameLayout.LayoutParams) lp;
                if (pp.bottomMargin != 0) { pp.bottomMargin = 0; painelInfo.setLayoutParams(pp); }
            }
        } catch (Throwable t) { /* painel continua */ }
    }
    void fecharPainelInfo() {
        // Só fecha o painel: seleção, radar, raio e língua ficam.
        painelInfoAberto = false;
        if (painelInfo != null) painelInfo.setVisibility(View.GONE);
        if (mapa != null) mapa.invalidate();
    }
    void atualizarIndicadorRole() {
        if (indicadorRole == null || painelInfoScroll == null) return;
        boolean temMais = false;
        try {
            temMais = painelInfoScroll.canScrollVertically(1)
                || (painelInfoScroll.getChildCount() > 0
                    && painelInfoScroll.getChildAt(0).getHeight()
                        > painelInfoScroll.getHeight() + painelInfoScroll.getScrollY() + dp(4));
        } catch (Throwable t) { temMais = false; }
        indicadorRole.setText(temMais
                ? tr("Role pra ver aeroporto e o resto  ↓",
                     "Scroll to see airport and the rest  ↓",
                     "Desliza para ver aeropuerto y el resto  ↓")
                : "");
        // INVISIBLE (nao GONE): reserva o lugar, conteudo nao pula
        // nem fica escondido atras do aviso (2.32).
        indicadorRole.setVisibility(temMais ? View.VISIBLE : View.INVISIBLE);
    }
    final Runnable buscaSugestoesAgrupada = () -> {
        try { if (campoLugar != null) buscarSugestoes(campoLugar.getText().toString().trim(), false); }
        catch (Throwable t) { /* sugestao falhou: digitar de novo */ }
    };

    @Override protected void onPause() {
        super.onPause();
      try {
        desregistrarBussola();
        Aviao.movimentoPausado = true;
        handler.removeCallbacks(ciclo); // sem buscar dado com o app escondido
        handler.removeCallbacks(tiqueDetalhe);
        handler.removeCallbacks(tentativaAutomatica);
        handler.removeCallbacks(buscaAgrupada);
        handler.removeCallbacks(buscaSugestoesAgrupada);
        handler.removeCallbacks(pinturaAgrupada);
        if (filaRotasRunnable != null) handler.removeCallbacks(filaRotasRunnable);
        if (refreshRotaRunnable != null) handler.removeCallbacks(refreshRotaRunnable);
        if (rolagemSelecaoRunnable != null) handler.removeCallbacks(rolagemSelecaoRunnable);
        filaRotasAgendada = false; refreshRotaAgendado = false;
        geracaoPosicao++; aguardandoPosicao = false;
        pararOuvintePosicao();
      } catch (Throwable t) { /* pausar nunca derruba */ }
    }
    void pararOuvintePosicao() {
        if (timeoutPosicao != null) {
            handler.removeCallbacks(timeoutPosicao);
            timeoutPosicao = null;
        }
        if (ouvintePosicao != null) {
            try {
                LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
                if (lm != null) lm.removeUpdates(ouvintePosicao);
            } catch (Throwable t) { /* já parado */ }
            ouvintePosicao = null;
        }
    }
    @Override protected void onResume() {
        super.onResume();
      try {
        if (girarComigo && !pausado) registrarBussola();
        Aviao.movimentoPausado = pausado;
        handler.removeCallbacks(ciclo);
        handler.removeCallbacks(tiqueDetalhe);
        handler.postDelayed(ciclo, CICLO_BUSCA_MS);
        handler.postDelayed(tiqueDetalhe, 250);
        if (temPosicao && !pausado && !exemplo) {
            if (falhasSeguidas > 0) reagendarTentativa();
            else buscar();
        }
        if (mapa != null) mapa.invalidate();
      } catch (Throwable t) { /* voltar pra tela nunca derruba */ }
    }
    @Override protected void onDestroy() {
        destruido = true;
        try { desregistrarBussola(); } catch (Throwable t) { /* segue */ }
        try { pararOuvintePosicao(); } catch (Throwable t) { /* segue */ }
        try { handler.removeCallbacksAndMessages(null); } catch (Throwable t) { /* segue */ }
        try { exec.shutdownNow(); } catch (Throwable t) { /* segue */ }
        try { rotaExec.shutdownNow(); } catch (Throwable t) { /* segue */ }
        try { prioridadeExec.shutdownNow(); } catch (Throwable t) { /* segue */ }
        try { sugestoesExec.shutdownNow(); } catch (Throwable t) { /* segue */ }
        super.onDestroy();
    }

    boolean prepararBussola() {
        if (sensorManager == null)
            sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sensorManager == null) return false;
        if (sensorRotacao == null)
            sensorRotacao = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
        if (sensorRotacao != null) return true;
        if (sensorMagnetico == null)
            sensorMagnetico = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
        if (sensorAcelerometro == null)
            sensorAcelerometro = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        return sensorMagnetico != null && sensorAcelerometro != null;
    }
    void registrarBussola() {
        if (bussolaRegistrada || !prepararBussola()) return;
        boolean registrou = false;
        try {
            if (sensorRotacao != null) {
                registrou = sensorManager.registerListener(
                        ouvinteBussola, sensorRotacao, SensorManager.SENSOR_DELAY_UI);
            } else {
                boolean mag = sensorManager.registerListener(
                        ouvinteBussola, sensorMagnetico, SensorManager.SENSOR_DELAY_UI);
                boolean acc = mag && sensorManager.registerListener(
                        ouvinteBussola, sensorAcelerometro, SensorManager.SENSOR_DELAY_UI);
                registrou = mag && acc;
            }
        } catch (Throwable t) {
            registrou = false;
        }
        if (!registrou) {
            // Segundo registro falhou: desliga o primeiro tambem,
            // sensor nao fica ligado ate o processo morrer.
            try { sensorManager.unregisterListener(ouvinteBussola); }
            catch (Throwable t) { /* segue */ }
        }
        bussolaRegistrada = registrou;
    }
    void desregistrarBussola() {
        if (sensorManager != null) {
            try { sensorManager.unregisterListener(ouvinteBussola); }
            catch (Throwable t) { /* segue */ }
        }
        bussolaRegistrada = false;
    }
    void atualizarBotaoGirar() {
        if (btnGirar == null) return;
        btnGirar.setText(girarComigo ? tr("🧭 Girar comigo: ligado","🧭 Turn with me: on","🧭 Girar conmigo: sí") : tr("🧭 Girar comigo: desligado","🧭 Turn with me: off","🧭 Girar conmigo: no"));
        btnGirar.setBackgroundColor(Color.parseColor(girarComigo ? "#047857" : "#1D4ED8"));
        btnGirar.setContentDescription(girarComigo
                ? tr("Girar comigo ligado. Toque para voltar o Norte pra cima.","Turn with me on. Tap for North up.","Girar conmigo activado. Toca para Norte arriba.")
                : tr("Girar comigo desligado. Toque para o mapa girar junto com você.","Turn with me off. Tap so the map turns with you.","Girar conmigo desactivado. Toca para que el mapa gire contigo."));
    }
    void salvarEscolhaGirar() {
        // 2.33: escolha vale so na sessao; reabrir volta ligado.
    }
    // Liga o giro de verdade. Sem bússola ou sem conseguir registrar,
    // avisa e volta pro Norte pra cima, sem travar. Retorna se ligou.
    boolean ligarGirarComigo(boolean avisarSucesso) {
        if (!prepararBussola()) {
            girarComigo = false;
            temAzimute = false;
            // Sem bússola no aparelho, guarda desligado pra não avisar
            // de novo a cada abertura.
            salvarEscolhaGirar();
            Toast.makeText(this,
                    tr("Este aparelho não tem bússola, então o mapa continua com o Norte pra cima.","This device has no compass, so the map stays North up.","Este dispositivo no tiene brújula, el mapa queda con el Norte arriba."),
                    Toast.LENGTH_LONG).show();
            atualizarBotaoGirar();
            return false;
        }
        girarComigo = true;
        temAzimute = false;
        valoresGravidade = null;
        valoresGeomagneticos = null;
        registrarBussola();
        if (!bussolaRegistrada) {
            girarComigo = false;
            Toast.makeText(this,
                    tr("Não consegui ligar a bússola agora. O mapa continua com o Norte pra cima.","Could not turn the compass on now. The map stays North up.","No pude activar la brújula ahora. El mapa queda con el Norte arriba."),
                    Toast.LENGTH_LONG).show();
            atualizarBotaoGirar();
            return false;
        }
        if (avisarSucesso) mostrarAvisoInteiro(
                tr("Girar comigo ligado: vire o corpo e o mapa gira junto. Avião na frente fica em cima.","Turn with me on: turn your body and the map turns too. A plane in front stays at the top.","Girar conmigo activado: gira tu cuerpo y el mapa gira también. El avión frente a ti queda arriba."));
        atualizarBotaoGirar();
        return true;
    }
    void alternarGirarComigo() {
        if (!girarComigo) {
            // Só salva a escolha se o giro ligou de verdade.
            if (ligarGirarComigo(true)) salvarEscolhaGirar();
        } else {
            girarComigo = false;
            temAzimute = false;
            desregistrarBussola();
            salvarEscolhaGirar();
            Toast.makeText(this, tr("Girar comigo desligado: Norte pra cima de novo.","Turn with me off: North up again.","Girar conmigo desactivado: Norte arriba otra vez."),
                    Toast.LENGTH_SHORT).show();
            atualizarBotaoGirar();
        }
        if (mapa != null) mapa.invalidate();
    }
    // Direção pra onde a pessoa está virada, a partir da matriz de rotação.
    // Com o celular mais deitado, manda o topo da tela; com ele mais em pé,
    // manda a direção pra onde a tela está apontando. Misturar os dois pela
    // força horizontal de cada um evita o salto quando a pessoa inclina.
    double azimuteDaMatriz(float[] matrizOriginal) {
        float[] matriz = matrizOriginal;
        try {
            Display tela = getWindowManager().getDefaultDisplay();
            int giroTela = tela == null ? Surface.ROTATION_0 : tela.getRotation();
            int eixoX = SensorManager.AXIS_X, eixoY = SensorManager.AXIS_Y;
            if (giroTela == Surface.ROTATION_90) {
                eixoX = SensorManager.AXIS_Y; eixoY = SensorManager.AXIS_MINUS_X;
            } else if (giroTela == Surface.ROTATION_180) {
                eixoX = SensorManager.AXIS_MINUS_X; eixoY = SensorManager.AXIS_MINUS_Y;
            } else if (giroTela == Surface.ROTATION_270) {
                eixoX = SensorManager.AXIS_MINUS_Y; eixoY = SensorManager.AXIS_X;
            }
            if (giroTela != Surface.ROTATION_0) {
                float[] remapeada = new float[9];
                if (SensorManager.remapCoordinateSystem(matrizOriginal, eixoX, eixoY, remapeada))
                    matriz = remapeada;
            }
        } catch (Exception ignored) {}
        // Colunas da matriz: eixos da tela no mundo (leste, norte, cima).
        double topoLeste = matriz[1], topoNorte = matriz[4];
        double frenteLeste = -matriz[2], frenteNorte = -matriz[5];
        double pesoTopo = topoLeste * topoLeste + topoNorte * topoNorte;
        double pesoFrente = frenteLeste * frenteLeste + frenteNorte * frenteNorte;
        double leste = topoLeste * pesoTopo + frenteLeste * pesoFrente;
        double norte = topoNorte * pesoTopo + frenteNorte * pesoFrente;
        if (Math.hypot(leste, norte) < 0.0001) return azimuteSuave;
        return (Math.toDegrees(Math.atan2(leste, norte)) + 360) % 360;
    }
    long ultimoInvalidateBussola = 0;
    void atualizarAzimute(double novo) {
        novo = (novo % 360 + 360) % 360;
        if (!temAzimute) {
            azimuteSuave = novo;
            temAzimute = true;
            if (mapa != null) mapa.invalidate();
            return;
        }
        double diferenca = ((novo - azimuteSuave + 540) % 360) - 180;
        if (Math.abs(diferenca) < 2.0) return; // zona morta maior: parado não treme
        double alpha = Math.abs(diferenca) > 60 ? 0.30 : 0.12;
        azimuteSuave = (azimuteSuave + diferenca * alpha + 360) % 360;
        long agoraInv = SystemClock.elapsedRealtime();
        if (mapa != null && !rolandoAgora() && naTela(mapa)
                && agoraInv - ultimoInvalidateBussola >= 100) {
            ultimoInvalidateBussola = agoraInv;
            mapa.agendarQuadro(); // mesmo relógio do movimento: sem redesenho dobrado
        }
    }
    double giroMapaGraus() {
        return girarComigo && temAzimute ? azimuteSuave : 0;
    }

    // Status curto (2.19): 3 linhas de 1 linha + aviso opcional.
    void mostrarStatus(String l1, String l2, String l3, String aviso) {
        if (status == null) return;
        setTextoSeMudou(status, l1 == null ? "" : l1);
        // Linha vazia some (abertura sem posicao tinha buraco de
        // 2 linhas); com texto, altura fixa de 1 linha, sem tremida.
        if (status2 != null) {
            setTextoSeMudou(status2, l2 == null ? "" : l2);
            int vis = (l2 == null || l2.isEmpty()) ? View.GONE : View.VISIBLE;
            if (status2.getVisibility() != vis) status2.setVisibility(vis);
        }
        if (status3 != null) {
            setTextoSeMudou(status3, l3 == null ? "" : l3);
            int vis = (l3 == null || l3.isEmpty()) ? View.GONE : View.VISIBLE;
            if (status3.getVisibility() != vis) status3.setVisibility(vis);
        }
        if (statusAviso != null) {
            String av = aviso == null ? "" : aviso;
            setTextoSeMudou(statusAviso, av);
            int vis = av.isEmpty() ? View.INVISIBLE : View.VISIBLE;
            if (statusAviso.getVisibility() != vis) statusAviso.setVisibility(vis);
        }
    }
    void pedirLocalizacao(String msg) {
        mostrarStatus("📍 " + tr("Toque em Minha posição","Tap My position","Toca Mi posición"),
                "", "", msg);
        setTextoSeMudou(listaTitulo, tr("Aviões por perto","Planes nearby","Aviones cerca"));
    }
    String horaDe(long ms) {
        return new SimpleDateFormat("HH:mm:ss", localeIdioma())
                .format(new Date(ms));
    }
    void atualizarStatus() {
        if (!temPosicao && !exemplo) {
            pedirLocalizacao(tr("Toque em 📍 Minha posição para começar a ver os aviões perto de você.","Tap 📍 My position to start seeing planes near you.","Toca 📍 Mi posición para ver los aviones cerca de ti."));
            return;
        }
        sincronizarAvioesComRaio();
        String l1, l2 = "", l3 = "";
        StringBuilder aviso = new StringBuilder();
        if (exemplo) {
            l1 = tr("👀 Exemplo fictício","👀 Fictional example","👀 Ejemplo ficticio");
            l2 = tr("Toque em Atualizar pra ver ao vivo","Tap Refresh to see live","Toca Actualizar para ver en vivo");
        } else if (ultimaBuscaBoaEm == 0) {
            // Ainda nenhuma busca boa: nada de fingir dado.
            l1 = tr("Buscando aviões…","Searching planes…","Buscando aviones…");
            l2 = centroNomeExibido() + " • " + raioKm + " km";
            if (!buscando && !ultimoErro.isEmpty())
                aviso.append(tr("⚠️ Ainda não consegui buscar. Vou tentar de novo sozinho; toque em Atualizar pra tentar já.",
                        "⚠️ Could not search yet. I will retry on my own; tap Refresh to try now.",
                        "⚠️ Aún no pude buscar. Reintentaré solo; toca Actualizar para intentar ahora."));
        } else {
            boolean raioBuscado = raioKm == raioUltimaBoa;
            int noSolo = 0;
            for (Aviao a : avioes) if (a.solo) noSolo++;
            // Linha 1 curta: contagem + raio + centro (corta com … se
            // o nome do lugar for gigante, sem quebrar a linha).
            // Contagem/lista/radar já estão filtrados no raio NOVO
            // (vídeo 24/12: dizia "5 aviões • 50 km" com botão e radar
            // em 25 km). Linha 1 é sempre o raio escolhido; o aviso
            // explica que a busca nova ainda não voltou.
            l1 = avioes.size() + (avioes.size() == 1 ? tr(" avião"," plane"," avión") : tr(" aviões"," planes"," aviones"))
                    + " • " + raioKm + " km • " + centroNomeExibido();
            if (!raioBuscado && ultimoErro.isEmpty())
                aviso.append(tr("Procurando aviões em " + raioKm + " km… a contagem pode subir quando a busca terminar.",
                        "Searching planes within " + raioKm + " km… the count may rise when the search finishes.",
                        "Buscando aviones en " + raioKm + " km… el conteo puede subir cuando termine la búsqueda."));
            // Linha 2 curta e de tamanho estável: buscando/ao vivo
            // trocam só o fim, sem mudar a quebra (tremida da 2.18).
            l2 = tr("Última boa ","Last good ","Última buena ") + horaDe(ultimaBuscaBoaEm)
                    + " • " + fonteUltimaBoa
                    + (pausado ? tr(" • ⏸ pausado"," • ⏸ paused"," • ⏸ pausado")
                               : buscando ? tr(" • buscando…"," • searching…"," • buscando…")
                                          : tr(" • ao vivo 10 s"," • live 10 s"," • en vivo 10 s"));
            l3 = (avioes.size() - noSolo) + tr(" voando"," flying"," volando")
                    + (noSolo > 0 ? ", " + noSolo + tr(" no solo"," on ground"," en tierra") : "");
            if (!avioes.isEmpty() && noSolo == avioes.size())
                aviso.append(aviso.length() > 0 ? "\n" : "")
                     .append(tr("Só avião no solo aqui agora — pode ser madrugada aí ou fonte fraca. Tente raio maior.",
                        "Only planes on the ground here now — may be night there or weak coverage. Try a larger radius.",
                        "Solo aviones en tierra aquí ahora — puede ser madrugada allí o cobertura débil. Prueba un radio mayor."));
            else if (centroEhLugar && !avioes.isEmpty() && avioes.size() - noSolo <= 2)
                aviso.append(aviso.length() > 0 ? "\n" : "")
                     .append(tr("Poucos aviões voando aqui agora — pode ser o horário ou fonte fraca nesta região. Tente um raio maior.",
                        "Few planes flying here now — may be the time of day or weak coverage in this region. Try a larger radius.",
                        "Pocos aviones volando aquí ahora — puede ser el horario o cobertura débil en esta región. Prueba un radio mayor."));
            if (!nomeCapitalAtual().isEmpty())
                aviso.append(aviso.length() > 0 ? "\n" : "")
                     .append(tr("Radar em " + nomeCapitalAtual() + ", capital de " + nomePaisAtual() + ".",
                        "Radar on " + nomeCapitalAtual() + ", capital of " + nomePaisAtual() + ".",
                        "Radar en " + nomeCapitalAtual() + ", capital de " + nomePaisAtual() + "."));
            else if (notaCentroGrande)
                aviso.append(aviso.length() > 0 ? "\n" : "")
                     .append(tr("Lugar bem grande: radar no meio dele. Se parecer vazio, busque uma cidade.",
                        "Very large place: radar in its middle. If it looks empty, search a city.",
                        "Lugar muy grande: radar en el medio. Si se ve vacío, busca una ciudad."));
            if (!ultimoErro.isEmpty()) {
                aviso.append(aviso.length() > 0 ? "\n" : "")
                     .append(tr("⚠️ Não consegui buscar agora; último dado bom das ",
                        "⚠️ Could not search now; last good data from ",
                        "⚠️ No pude buscar ahora; último dato bueno de las "))
                     .append(horaDe(ultimaBuscaBoaEm))
                     .append(tr(" ("," ("," (")).append(fonteUltimaBoa).append(").");
                if (!raioBuscado)
                    aviso.append(tr(" Ainda não consegui buscar o raio de "," Still could not search radius "," Aún no pude buscar el radio de "))
                         .append(raioKm).append(" km.");
                aviso.append(tr(" Vou tentar de novo sozinho."," I will retry on my own."," Reintentaré solo."));
            }
            if (avioes.isEmpty() && ultimoErro.isEmpty() && raioBuscado)
                aviso.append(aviso.length() > 0 ? "\n" : "")
                     .append(tr("Nenhum avião transmitindo agora nesse raio. Tente raio maior ou uma cidade; aqui pode ter poucos receptores (fonte fraca).",
                        "No plane transmitting now in this radius. Try a larger radius or a city; coverage may be weak here.",
                        "Ningún avión transmitiendo ahora en este radio. Prueba un radio mayor o una ciudad; la cobertura puede ser débil aquí."));
        }
        if (avisoTemporario != null && !avisoTemporario.isEmpty())
            aviso.append(aviso.length() > 0 ? "\n" : "").append(avisoTemporario);
        mostrarStatus(l1, l2, l3, aviso.toString());
        setTextoSeMudou(listaTitulo, tr("Aviões por perto (","Planes nearby (","Aviones cerca (") + avioes.size() + ")");
    }

    // Trocar o raio redesenha o mapa na hora com a escala nova. Sem
    // filtrar, avião do raio antigo aparece fora do círculo até a busca
    // nova voltar — e ela podia nem sair (busca em andamento ou trava
    // de 4 s), só no ciclo de 10 s. Então: filtra já, invalida o
    // resultado em andamento e força a busca do raio novo.
    void trocarRaio(int novoRaio) {
        // Toque leve (2.18): nada de redesenhar lista/detalhe/status
        // aqui dentro. Muda o raio, filtra, destaca o botão, agenda
        // UMA pintura agrupada e UMA busca do último raio pedido.
        // Ida e volta rápida 25-50-100-150 vira 1 pintura + 1 busca.
        limiteCartoes = CARTOES_POR_JANELA;
        raioKm = novoRaio;
        salvarLugarAtual();
        exemplo = false;
        geracaoBusca++;
        filtrarForaDoRaio();
        atualizarBotoesRaio();
        if (mapa != null) mapa.invalidate();
        agendarPintura();
        if (temPosicao) {
            // Troca rápida de raio não dispara uma busca por toque:
            // espera um instante e busca só o último raio pedido.
            handler.removeCallbacks(buscaAgrupada);
            handler.postDelayed(buscaAgrupada, 800);
        } else {
            pedirLocalizacao(tr("Toque em 📍 Minha posição para começar a ver os aviões perto de você.","Tap 📍 My position to start seeing planes near you.","Toca 📍 Mi posición para ver los aviones cerca de ti."));
        }
    }

    // Tira da tela quem já está fora do raio atual (pela posição
    // mostrada, que anda entre uma busca e outra). É isto que mantém
    // contagem, lista e mapa iguais: avião fora do círculo não fica
    // contado na lista invisível no mapa. Devolve se algo saiu.
    boolean sincronizarAvioesComRaio() {
        if (!temPosicao) return false;
        boolean mudou = false;
        Iterator<Aviao> it = avioes.iterator();
        while (it.hasNext()) {
            Aviao a = it.next();
            double[] agora = a.latLonAgora();
            if (!Double.isFinite(agora[0]) || !Double.isFinite(agora[1])) {
                it.remove();
                if (a == selecionado) selecionado = null;
                mudou = true;
                continue;
            }
            a.distKm = distanciaKm(centroLat, centroLon, agora[0], agora[1]);
            a.rumoDeMim = rumoGraus(centroLat, centroLon, agora[0], agora[1]);
            // Histerese de borda (2.32): quem esta a ate 3% (min.
            // 2 km) alem do raio fica, encostado na borda do radar,
            // em vez de sumir e voltar a cada busca.
            if (a.distKm > raioKm + Math.max(2, raioKm * 0.03)) {
                it.remove();
                if (a == selecionado) selecionado = null;
                mudou = true;
            }
        }
        return mudou;
    }
    void filtrarForaDoRaio() { sincronizarAvioesComRaio(); }

    // Se a posição mostrada (estimada/deslizando) ficou fora do raio mas
    // o dado da fonte diz que o avião está dentro, encaixa a exibição no
    // dado real. Sem isto, ele entrava na contagem/lista mas o desenho
    // pulava quem estava fora do círculo: “1 avião” com o mapa vazio.
    void ajustarExibicaoAoRaio(Aviao a) {
        if (temPosicao) ajustarExibicaoAoRaio(a, centroLat, centroLon, raioKm);
    }
    void ajustarExibicaoAoRaio(Aviao a, double clat, double clon, int raio) {
        double[] mostrada = a.latLonAgora();
        double distMostrada = distanciaKm(clat, clon, mostrada[0], mostrada[1]);
        if (distMostrada <= raio) return;
        double[] alvo = a.alvoAgora();
        double distAlvo = distanciaKm(clat, clon, alvo[0], alvo[1]);
        if (distAlvo <= raio) {
            a.exibLat = alvo[0]; a.exibLon = alvo[1];
            a.exibicaoPronta = true;
            a.ultimoQuadroMs = SystemClock.elapsedRealtime();
        } else {
            double distMedida = distanciaKm(clat, clon, a.lat, a.lon);
            if (distMedida <= raio) {
                a.exibLat = a.lat; a.exibLon = a.lon;
                a.exibicaoPronta = true;
                a.ultimoQuadroMs = SystemClock.elapsedRealtime();
            }
        }
    }

    void buscar() { buscarInterno(BUSCA_CICLO); }

    // Espera crescente após falha: 10 s, 20 s, 40 s, 40 s...
    long esperaAposFalhaMs() {
        int exp = Math.min(Math.max(falhasSeguidas - 1, 0), 2);
        return 10000L << exp;
    }
    void reagendarTentativa() {
        handler.removeCallbacks(tentativaAutomatica);
        if (pausado || exemplo || !temPosicao || falhasSeguidas == 0) return;
        long espera = proximaTentativaEm - System.currentTimeMillis();
        if (espera < 0) espera = 0;
        handler.postDelayed(tentativaAutomatica, espera);
    }
    void agendarRetryAposFalha() {
        long agora = System.currentTimeMillis();
        long espera = esperaAposFalhaMs();
        // Não tenta antes de alguma fonte sair da pausa dela, mas também
        // não espera mais que 60 s: a tentativa seguinte alterna a fonte.
        long primeiraLivre = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long livre = fonteFalhouEm[i] == 0 ? agora
                    : fonteFalhouEm[i] + PAUSA_FONTE_MS[i];
            primeiraLivre = Math.min(primeiraLivre, livre);
        }
        if (primeiraLivre > agora)
            espera = Math.max(espera, Math.min(primeiraLivre - agora, 60000));
        proximaTentativaEm = agora + espera;
        reagendarTentativa();
    }

    void buscarInterno(int modo) {
        if (!temPosicao) {
            pedirLocalizacao(tr("Toque em 📍 Minha posição para começar a ver os aviões perto de você.","Tap 📍 My position to start seeing planes near you.","Toca 📍 Mi posición para ver los aviones cerca de ti."));
            return;
        }
        if (buscando) {
            // Não perde o pedido: quando a busca atual terminar, busca
            // de novo já com o raio/centro novo (só o último pedido).
            if (modo != BUSCA_CICLO) buscaPendente = true;
            return;
        }
        long agoraMs = System.currentTimeMillis();
        if (modo == BUSCA_CICLO || modo == BUSCA_FORCAR) {
            // Em espera após falha, ciclo e troca de raio não martelam a
            // fonte: a tentativa marcada busca o raio atual quando vencer.
            if (falhasSeguidas > 0 && agoraMs < proximaTentativaEm) {
                reagendarTentativa();
                atualizarStatus();
                return;
            }
        }
        if (modo != BUSCA_MANUAL && agoraMs - ultimaTentativaEm < 4000) {
            // Agrupa pedidos colados: uma busca só, com o último raio.
            handler.removeCallbacks(buscaAgrupada);
            handler.postDelayed(buscaAgrupada, 4000 - (agoraMs - ultimaTentativaEm));
            return;
        }
        if (modo == BUSCA_MANUAL) {
            handler.removeCallbacks(tentativaAutomatica);
            handler.removeCallbacks(buscaAgrupada);
        }
        ultimaTentativaEm = agoraMs;
        buscando = true;
        atualizarStatus();
        final double clat = centroLat, clon = centroLon;
        final int raio = raioKm;
        final int geracao = geracaoBusca;
        // Ordem das fontes decidida aqui (thread da tela): começa na
        // próxima da rotação e segue a fila; fonte em pausa após falha
        // é pulada. Manual (Atualizar) tenta as três, na ordem da fila.
        final int fonteInicial = proximaFonte;
        final boolean[] fonteLivre = new boolean[3];
        for (int i = 0; i < 3; i++)
            fonteLivre[i] = modo == BUSCA_MANUAL || fonteFalhouEm[i] == 0
                    || agoraMs - fonteFalhouEm[i] >= PAUSA_FONTE_MS[i];
        // Foto da lista antiga + seleção, tirada na tela (barato):
        // merge e rotas rodam no fundo com ela, sem tocar na lista viva.
        final List<Aviao> fotoAntigos = new ArrayList<>(avioes);
        final String chaveSelFoto = selecionado != null ? selecionado.chave() : null;
        final int limiteFoto = limiteCartoes;
        final int raioUltimaBoaCapturado = raioUltimaBoa;
        final boolean[] fechamentoPostado = {false};
        boolean enfileirou = executarSeguro(exec, () -> {
            List<Aviao> achados = null;
            String f = "";
            boolean[] tentou = new boolean[3];
            boolean[] deuCerto = new boolean[3];
            int fonteBoa = -1;
            for (int vez = 0; vez < 3; vez++) {
                int idx = (fonteInicial + vez) % 3;
                if (!fonteLivre[idx]) continue;
                // Uma fonte só basta normalmente. Se ela veio vazia/
                // quase vazia num raio grande, ou despencou vs. lista
                // anterior, confirma numa segunda e JUNTA as duas:
                // Brasília/Japão não somem por cobertura de uma fonte.
                // 2.32: troca de raio/centro confirma numa segunda
                // fonte e junta antes de publicar, pra contagem nao
                // pular 6 -> 48 -> 52 parecendo aviao sumindo.
                boolean precisaConfirmar = achados != null
                        && ((raio >= 50 && achados.size() <= 2)
                            || raio != raioUltimaBoaCapturado
                            || achados.size() > 60
                            || (fotoAntigos.size() >= 8
                                && achados.size() * 5 < fotoAntigos.size() * 2));
                if (achados != null && !precisaConfirmar) break;
                tentou[idx] = true;
                try {
                    List<Aviao> desta;
                    if (idx == FONTE_OPENSKY) desta = buscarOpenSky(clat, clon, raio);
                    else if (idx == FONTE_ADSB_LOL) desta = buscarAdsbLol(clat, clon, raio);
                    else desta = buscarAdsbFi(clat, clon, raio);
                    if (achados == null) achados = desta;
                    else achados.addAll(desta);
                    f = f.isEmpty() ? NOME_FONTE[idx] : f + "+" + NOME_FONTE[idx];
                    deuCerto[idx] = true;
                    fonteBoa = idx;
                } catch (Exception e) { /* pausa e rotação tratadas na volta */ }
            }
            // Merge + filtro do raio + cache de rotas FORA da tela:
            // a thread da tela só troca a lista pronta e pinta.
            List<Aviao> mesclados = null;
            List<Aviao> consultarRotas = new ArrayList<>();
            int[] ficouFila = {0};
            if (achados != null) {
                try {
                    mesclados = mesclarAvioes(achados, fotoAntigos, clat, clon, raio);
                    Iterator<Aviao> itm = mesclados.iterator();
                    while (itm.hasNext()) {
                        Aviao a = itm.next();
                        double[] agoraPos = a.latLonAgora();
                        a.distKm = distanciaKm(clat, clon, agoraPos[0], agoraPos[1]);
                        a.rumoDeMim = rumoGraus(clat, clon, agoraPos[0], agoraPos[1]);
                        if (a.distKm > raio + Math.max(2, raio * 0.03)) itm.remove();
                    }
                    if (mesclados.size() > 300) {
                        ordenar(mesclados);
                        mesclados = new ArrayList<>(mesclados.subList(0, 300));
                    }
                    consultarRotas = prepararRotasForaDaTela(
                            mesclados, chaveSelFoto, limiteFoto, ficouFila);
                } catch (Throwable t) {
                    mesclados = achados; // fundo falhou: entrega o dado cru
                }
            }
            final List<Aviao> fim = mesclados;
            final List<Aviao> fimConsultar = consultarRotas;
            final boolean fimFila = ficouFila[0] == 1;
            final String ff = f;
            final boolean[] tTentou = tentou, tCerto = deuCerto;
            final int tFonteBoa = fonteBoa;
            fechamentoPostado[0] = true;
            postSeguro(() -> {
                buscando = false; // primeiro de tudo: nunca trava ligado
                if (destruido) return;
                long agora = System.currentTimeMillis();
                boolean tentouAlguma = false;
                for (int i = 0; i < 3; i++) {
                    if (tTentou[i]) {
                        tentouAlguma = true;
                        fonteFalhouEm[i] = tCerto[i] ? 0 : agora;
                    }
                }
                // Rotação: deu certo numa fonte, a próxima busca começa
                // na seguinte (espalha o uso e poupa o limite de cada
                // uma). Falhou tudo, a próxima tentativa começa na
                // fonte seguinte à que começou esta.
                if (tFonteBoa >= 0) proximaFonte = (tFonteBoa + 1) % 3;
                else if (tentouAlguma) proximaFonte = (fonteInicial + 1) % 3;
                if (geracao != geracaoBusca) {
                    // Raio ou centro mudou no meio: este resultado é do
                    // raio antigo, não entra na tela. Busca o novo já
                    // (agrupado/respeitando espera, sem martelar).
                    buscaPendente = false;
                    if (fim == null) {
                        falhasSeguidas++;
                        ultimoErro = "falha";
                        agendarRetryAposFalha();
                    }
                    buscarInterno(BUSCA_FORCAR);
                    atualizarStatus();
                    return;
                }
                if (fim != null) {
                    String chaveSel = selecionado != null ? selecionado.chave() : null;
                    avioes.clear(); avioes.addAll(fim);
                    ultimaBuscaBoaEm = agora;
                    fonteUltimaBoa = ff;
                    fonteUltimaBoaIdx = tFonteBoa;
                    if (tFonteBoa >= 0) fonteBoaEm[tFonteBoa] = agora;
                    raioUltimaBoa = raio;
                    ultimoErro = "";
                    falhasSeguidas = 0;
                    proximaTentativaEm = 0;
                    handler.removeCallbacks(tentativaAutomatica);
                    selecionado = null;
                    String chaveBusca = chaveSel != null ? chaveSel
                            : chaveSelecionadoRestaurar;
                    if (chaveBusca != null)
                        for (Aviao a : avioes)
                            if (a.chave().equals(chaveBusca)) { selecionado = a; break; }
                    if (selecionado != null) chaveSelecionadoRestaurar = null;
                    // Cache de rota já aplicado no fundo; aqui só dispara
                    // as consultas que faltam (rede fora da tela).
                    for (Aviao a : fimConsultar) consultarRota(a);
                    if (fimFila && !filaRotasAgendada) {
                        filaRotasAgendada = true;
                        filaRotasRunnable = () -> {
                            filaRotasAgendada = false;
                            try { prepararRotas(); }
                            catch (Throwable t) { /* próxima busca tenta */ }
                        };
                        handler.postDelayed(filaRotasRunnable, 1500);
                    }
                } else {
                    // Falha nunca vira “zero avião” nem dado novo: mantém
                    // o último dado bom (se houver), marca o erro e agenda
                    // a próxima tentativa sozinho, alternando a fonte.
                    falhasSeguidas++;
                    ultimoErro = "falha";
                    agendarRetryAposFalha();
                }
                if (rolandoAgora()) {
                    // Dado novo chegou no meio da rolagem: guarda e
                    // pinta quando parar (tiqueDetalhe), sem engasgar.
                    atualizacaoPendente = true;
                } else {
                    desenharLista();
                    if (naTela(mapa)) mapa.invalidate();
                    atualizarStatus();
                    mostrarDetalhe();
                }
                if (buscaPendente) {
                    buscaPendente = false;
                    buscarInterno(BUSCA_FORCAR);
                }
            });
        }, () -> {
            // Tarefa morreu antes de postar o fechamento: limpa o
            // estado aqui, conta a falha e agenda nova tentativa.
            if (fechamentoPostado[0]) return;
            postSeguro(() -> {
                buscando = false;
                if (destruido) return;
                falhasSeguidas++;
                ultimoErro = "falha";
                agendarRetryAposFalha();
                atualizarStatus();
                if (buscaPendente) {
                    buscaPendente = false;
                    buscarInterno(BUSCA_FORCAR);
                }
            });
        });
        if (!enfileirou) {
            buscando = false;
            falhasSeguidas++;
            ultimoErro = "falha";
            agendarRetryAposFalha();
            atualizarStatus();
        }
    }

    // Junta o dado novo com o que já estava na tela: mesmo avião mantém a
    // posição mostrada (desliza até a correção, sem pular), a rota já
    // achada e o lugar na lista. Só entra/sai quem realmente entrou/saiu.
    // Identidade só melhora, nunca piora: callsign > matrícula > tipo.
    static void completarIdentidade(Aviao destino, Aviao fonte) {
        if (fonte.callsignReal && nomeUtil(fonte.voo)
                && (!destino.callsignReal || !nomeUtil(destino.voo))) {
            destino.voo = fonte.voo;
            destino.callsignReal = true;
        } else if (!nomeUtil(destino.voo) && nomeUtil(fonte.voo)) {
            destino.voo = fonte.voo;
        }
        if (!nomeUtil(destino.registro) && nomeUtil(fonte.registro))
            destino.registro = fonte.registro;
        if (!nomeUtil(destino.voo) && nomeUtil(destino.registro))
            destino.voo = destino.registro;
        if (destino.tipo.isEmpty()) destino.tipo = fonte.tipo;
        if (destino.paisOrigem.isEmpty()) destino.paisOrigem = fonte.paisOrigem;
        if (destino.id.isEmpty() && fonte.id != null)
            destino.id = fonte.id.trim().replaceFirst("^~", "").toLowerCase(Locale.ROOT);
    }

    static double diferencaRumo(double a, double b) {
        return Math.abs(((a - b + 540) % 360) - 180);
    }
    // Duplicado de duas fontes: posição/rumo do dado mais novo e
    // completo vencem. Antes ficava o primeiro da lista, mesmo se
    // fosse a fonte atrasada com rumo oposto (avião de ré).
    static void completarCinematica(Aviao destino, Aviao fonte) {
        boolean fonteMaisNova = fonte.posEmMs > destino.posEmMs + 2000;
        boolean fonteCompleta = fonte.velKmh >= 0 && fonte.rumo >= 0;
        boolean destinoIncompleto = destino.velKmh < 0 || destino.rumo < 0;
        if ((fonteMaisNova && fonteCompleta) || destinoIncompleto) {
            if (fonteMaisNova) {
                destino.lat = fonte.lat; destino.lon = fonte.lon;
                destino.posEmMs = fonte.posEmMs;
                destino.solo = fonte.solo;
                if (fonte.altM >= 0) destino.altM = fonte.altM;
            }
            if (fonte.velKmh >= 0) destino.velKmh = fonte.velKmh;
            if (fonte.rumo >= 0) destino.rumo = fonte.rumo;
            if (fonte.rumoNariz >= 0) destino.rumoNariz = fonte.rumoNariz;
        }
        if (destino.squawk.isEmpty()) destino.squawk = fonte.squawk;
        // Campos do piloto: dado novo presente vence; ausente nao apaga
        // o que a outra fonte ja tinha mostrado.
        if (Double.isFinite(fonte.navAltM)) destino.navAltM = fonte.navAltM;
        if (Double.isFinite(fonte.navRumo)) destino.navRumo = fonte.navRumo;
        if (!fonte.navModos.isEmpty()) destino.navModos = fonte.navModos;
        if (Double.isFinite(fonte.iasKmh)) destino.iasKmh = fonte.iasKmh;
        if (Double.isFinite(fonte.tasKmh)) destino.tasKmh = fonte.tasKmh;
        if (Double.isFinite(fonte.mach)) destino.mach = fonte.mach;
        if (Double.isFinite(fonte.oatC)) destino.oatC = fonte.oatC;
        if (Double.isFinite(fonte.ventoDir)) destino.ventoDir = fonte.ventoDir;
        if (Double.isFinite(fonte.ventoKmh)) destino.ventoKmh = fonte.ventoKmh;
        if (destino.categoria.isEmpty()) destino.categoria = fonte.categoria;
        destino.militar = destino.militar || fonte.militar;
        if (Double.isNaN(destino.taxaVerticalFtMin))
            destino.taxaVerticalFtMin = fonte.taxaVerticalFtMin;
    }

    static boolean idsConflitam(Aviao x, Aviao y) {
        return x.id != null && y.id != null && !x.id.isEmpty() && !y.id.isEmpty()
                && !x.id.equalsIgnoreCase(y.id);
    }
    // Tira TODOS os apelidos do mesmo objeto do mapa (identidade que
    // melhorou no dedupe deixava chave velha apontando pro mesmo
    // aviao, e ele entrava duplicado nos restantes).
    static void removerValorMapa(Map<String, Aviao> mapa, Aviao alvo) {
        Iterator<Map.Entry<String, Aviao>> it = mapa.entrySet().iterator();
        while (it.hasNext()) if (it.next().getValue() == alvo) it.remove();
    }
    static void indexarIdentidade(Map<String, Aviao> porChave,
            Map<String, List<Aviao>> porVoo,
            Map<String, List<Aviao>> porRegistro, Aviao a) {
        porChave.put(a.chave(), a);
        if (nomeUtil(a.voo)) {
            List<Aviao> l = porVoo.computeIfAbsent(a.voo, k -> new ArrayList<>());
            if (!l.contains(a)) l.add(a);
        }
        if (nomeUtil(a.registro)) {
            List<Aviao> l = porRegistro.computeIfAbsent(
                    a.registro.toUpperCase(Locale.ROOT), k -> new ArrayList<>());
            if (!l.contains(a)) l.add(a);
        }
    }
    List<Aviao> mesclarAvioes(List<Aviao> novos) {
        return mesclarAvioes(novos, new ArrayList<>(avioes), centroLat, centroLon, raioKm);
    }
    // Merge fora da thread da tela (2.18): recebe foto da lista antiga
    // e centro/raio capturados; a tela só troca a lista pronta.
    List<Aviao> mesclarAvioes(List<Aviao> novos, List<Aviao> antigos,
                              double clat, double clon, int raio) {
        // Teto de entrada ANTES do merge: fonte defeituosa/maliciosa
        // com milhares de itens nao trava a fila unica (P1-4).
        if (novos.size() > 400) {
            ordenar(novos);
            novos = new ArrayList<>(novos.subList(0, 400));
        }
        long agora = System.currentTimeMillis();
        Map<String, Aviao> porChave = new HashMap<>();
        Map<String, List<Aviao>> porVoo = new HashMap<>();
        Map<String, List<Aviao>> porRegistro = new HashMap<>();
        for (Aviao a : novos) {
            a.id = a.id == null ? "" : a.id.trim().replaceFirst("^~", "").toLowerCase(Locale.ROOT);
            Aviao ja = porChave.get(a.chave());
            if (ja != null && idsConflitam(a, ja)) ja = null;
            if (ja == null && nomeUtil(a.voo)) {
                List<Aviao> mesmoVoo = porVoo.get(a.voo);
                if (mesmoVoo != null) for (Aviao cand : mesmoVoo)
                    if (!idsConflitam(a, cand)
                            && distanciaKm(a.lat, a.lon, cand.lat, cand.lon) < 3) { ja = cand; break; }
            }
            if (ja == null && nomeUtil(a.registro)) {
                List<Aviao> mesmoReg = porRegistro.get(a.registro.toUpperCase(Locale.ROOT));
                if (mesmoReg != null) for (Aviao cand : mesmoReg)
                    if (!idsConflitam(a, cand)
                            && distanciaKm(a.lat, a.lon, cand.lat, cand.lon) < 10) { ja = cand; break; }
            }
            if (ja != null) {
                // Duplicado de fontes juntas: fica o mais rico, completa
                // o outro. Nome conhecido nunca é apagado por "sem nome".
                completarIdentidade(ja, a);
                completarIdentidade(a, ja);
                completarCinematica(ja, a);
                // Identidade pode ter melhorado (ganhou callsign/id):
                // reindexa, senao a terceira fonte do mesmo aviao nao
                // acha o par e sobra duplicado.
                indexarIdentidade(porChave, porVoo, porRegistro, ja);
                continue;
            }
            indexarIdentidade(porChave, porVoo, porRegistro, a);
        }
        List<Aviao> out = new ArrayList<>();
        java.util.Set<String> idsNaSaida = new java.util.HashSet<>();
        for (Aviao antigo : antigos) {
            antigo.id = antigo.id == null ? "" : antigo.id.trim().replaceFirst("^~", "").toLowerCase(Locale.ROOT);
            Aviao novo = porChave.get(antigo.chave());
            if (novo != null && idsConflitam(antigo, novo)) novo = null;
            if (novo == null && nomeUtil(antigo.voo)) {
                List<Aviao> mesmoVoo = porVoo.get(antigo.voo);
                if (mesmoVoo != null) for (Aviao cand : mesmoVoo) {
                    if (porChave.containsValue(cand) && !idsConflitam(antigo, cand)
                            && distanciaKm(antigo.lat, antigo.lon, cand.lat, cand.lon) < 35) {
                        novo = cand; break;
                    }
                }
            }
            if (novo == null && nomeUtil(antigo.registro)) {
                List<Aviao> mesmoReg = porRegistro.get(antigo.registro.toUpperCase(Locale.ROOT));
                if (mesmoReg != null) for (Aviao cand : mesmoReg) {
                    if (porChave.containsValue(cand) && !idsConflitam(antigo, cand)
                            && distanciaKm(antigo.lat, antigo.lon, cand.lat, cand.lon) < 35) {
                        novo = cand; break;
                    }
                }
            }
            if (novo == null) {
                // Sem id/nome nas duas fontes: mesmo lugar+altura+velocidade
                // é o mesmo avião, não um novo sem nome piscando. Mas id
                // diferente NUNCA casa: era o aviao duplicado/roubado
                // em aeroporto lotado (auditoria logica bug 1).
                Aviao melhor = null; double melhorDist = 8;
                for (Aviao cand : porChave.values()) {
                    if (idsConflitam(antigo, cand)) continue;
                    double d = distanciaKm(antigo.lat, antigo.lon, cand.lat, cand.lon);
                    if (d >= melhorDist) continue;
                    boolean altOk = antigo.altM < 0 || cand.altM < 0
                            || Math.abs(antigo.altM - cand.altM) < 900;
                    boolean velOk = antigo.velKmh < 0 || cand.velKmh < 0
                            || Math.abs(antigo.velKmh - cand.velKmh) < 180;
                    if (altOk && velOk) { melhor = cand; melhorDist = d; }
                }
                if (melhor != null) novo = melhor;
            }
            if (novo == null) {
                if (antigo.vistoEmMs > 0
                        && agora - antigo.vistoEmMs <= TOLERANCIA_AUSENCIA_MS
                        && (antigo.id.isEmpty() || idsNaSaida.add(antigo.id)))
                    out.add(antigo);
                continue;
            }
            removerValorMapa(porChave, novo);
            if (!novo.id.isEmpty() && !idsNaSaida.add(novo.id)) continue; // id nunca duplica
            novo.vistoEmMs = agora;
            // Voo trocou no mesmo hex: rota do voo anterior NAO acompanha
            // (mostrava GRU->GIG com nome novo). Squawk/taxa sao estado,
            // nao identidade: nao herdam (emergencia fantasma 7700).
            boolean trocouVoo = novo.callsignReal && antigo.callsignReal
                    && nomeUtil(novo.voo) && nomeUtil(antigo.voo)
                    && !novo.voo.equalsIgnoreCase(antigo.voo);
            protegerRumoAbsurdo(antigo, novo);
            novo.copiarExibicaoDe(antigo);
            ajustarExibicaoAoRaio(novo, clat, clon, raio);
            completarIdentidade(novo, antigo);
            if (novo.id.isEmpty()) novo.id = antigo.id;
            novo.uidSemId = antigo.uidSemId;
            novo.militar = novo.militar || antigo.militar;
            novo.identidadeEstado = antigo.identidadeEstado;
            novo.idTipo = antigo.idTipo; novo.idFabricante = antigo.idFabricante;
            novo.idDono = antigo.idDono; novo.idPaisIso = antigo.idPaisIso;
            novo.idRegistro = antigo.idRegistro;
            if (trocouVoo) {
                novo.rotaTexto = ""; novo.rotaDetalhe = "";
                novo.rotaEstado = ROTA_DESCONHECIDA;
                novo.rotaIncompativel = false;
                novo.rotaAeroportos = new ArrayList<>();
                novo.rotaCacheAplicado = null;
                novo.rotaAplicadaLat = Double.NaN;
                novo.rotaAplicadaLon = Double.NaN;
            } else {
                // Rota acompanha o avião mesmo se esta fonte veio sem nome.
                novo.rotaTexto = antigo.rotaTexto;
                novo.rotaDetalhe = antigo.rotaDetalhe;
                novo.rotaEstado = antigo.rotaEstado;
                novo.rotaIncompativel = antigo.rotaIncompativel;
                novo.rotaAeroportos = antigo.rotaAeroportos;
                novo.rotaCacheAplicado = antigo.rotaCacheAplicado;
                novo.rotaAplicadaLat = antigo.rotaAplicadaLat;
                novo.rotaAplicadaLon = antigo.rotaAplicadaLon;
            }
            out.add(novo);
        }
        List<Aviao> restantes = new ArrayList<>();
        java.util.Set<Aviao> jaRestante =
                Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Aviao cand : porChave.values())
            if (jaRestante.add(cand)) restantes.add(cand);
        ordenar(restantes);
        for (Aviao novo : restantes) {
            if (!novo.id.isEmpty() && !idsNaSaida.add(novo.id)) continue;
            novo.vistoEmMs = agora;
            novo.prepararExibicao();
            ajustarExibicaoAoRaio(novo, clat, clon, raio);
            out.add(novo);
        }
        return out;
    }

    // Avião "andando de ré" (reforçado na 2.25, relato do vídeo):
    // causas reais encontradas: (1) fonte manda rumo momentâneo
    // oposto/lateral; (2) a proteção antiga ACEITAVA o rumo absurdo
    // se ele repetisse no ciclo seguinte, mesmo com o deslocamento
    // confirmando o rumo antigo; (3) velocidade baixa/no solo
    // pulava a proteção; (4) duplicado de fontes ficava com o
    // primeiro dado, mesmo atrasado; (5) a correção suave puxava o
    // desenho pra trás até um alvo atrasado (ver latLonAgora).
    // Regra nova: quem manda é o deslocamento medido entre as duas
    // posições. Rumo novo que discorda >75 graus do caminho real,
    // enquanto o antigo concorda, é ignorado quantas vezes repetir.
    // Curva de verdade é aceita quando o caminho confirma o rumo
    // novo. No solo/lento, o triângulo aponta pra direção do
    // movimento medido (taxi/pushback sem parecer ré); parado,
    // mantém o rumo anterior/nariz.
    void protegerRumoAbsurdo(Aviao antigo, Aviao novo) {
        if (novo.rumo < 0) {
            novo.rumo = antigo.rumo;
            novo.rumosSuspeitos = antigo.rumosSuspeitos;
            return;
        }
        double deslocKm = distanciaKm(antigo.lat, antigo.lon, novo.lat, novo.lon);
        double dtSeg = (novo.posEmMs - antigo.posEmMs) / 1000.0;
        double velMedia = Math.max(0, (Math.max(0, antigo.velKmh)
                + Math.max(0, novo.velKmh)) / 2.0);
        double esperadoKm = velMedia / 3600.0 * Math.max(0, dtSeg);
        boolean deslocConfiavel = dtSeg >= 2 && dtSeg <= 180
                && deslocKm >= 0.35
                && deslocKm >= esperadoKm * 0.18
                && deslocKm <= Math.max(3.0, esperadoKm * 2.2 + 1.5);
        double rumoDesloc = deslocKm > 0.01
                ? rumoGraus(antigo.lat, antigo.lon, novo.lat, novo.lon) : -1;

        boolean lento = novo.velKmh < 90; // inclui vel desconhecida (-1)
        if (novo.solo || lento) {
            boolean deslocSolo = dtSeg >= 2 && dtSeg <= 180
                    && deslocKm >= 0.08 && deslocKm <= Math.max(1.5, esperadoKm * 3 + 0.5);
            if (deslocSolo && rumoDesloc >= 0
                    && diferencaRumo(novo.rumo, rumoDesloc) > 60) {
                novo.rumo = rumoDesloc; // aponta pra onde anda
            } else if (antigo.rumo >= 0 && (novo.velKmh < 60
                    || (novo.solo && novo.velKmh < 25))) {
                novo.rumo = antigo.rumo; // parado/lento: rumo da fonte oscila
            }
            novo.rumosSuspeitos = 0;
            return;
        }
        if (antigo.rumo < 0) { novo.rumosSuspeitos = 0; return; }
        if (deslocConfiavel && rumoDesloc >= 0) {
            double difNovo = diferencaRumo(novo.rumo, rumoDesloc);
            double difAntigo = diferencaRumo(antigo.rumo, rumoDesloc);
            if (difNovo > 75 && difAntigo <= 75) {
                novo.rumo = antigo.rumo;
                novo.rumosSuspeitos = antigo.rumosSuspeitos + 1;
                return;
            }
            if (difNovo <= 60) { novo.rumosSuspeitos = 0; return; }
            // Caminho no meio dos dois (curva fechada): aceita o novo,
            // o giro do desenho é limitado por velocidade.
            novo.rumosSuspeitos = 0;
            return;
        }
        // Sem deslocamento confiável: virada >75 graus de uma vez,
        // rápido e no ar, não acontece em poucos segundos. Segura o
        // rumo antigo até o caminho confirmar; repetir o absurdo
        // NÃO libera mais (era a brecha da ré). Só depois de uma
        // ausência longa (curva real possível) aceita.
        // Sem teto de repeticoes: posicao congelada repetindo rumo
        // absurdo segurava 4 ciclos e liberava no 5o (bug 5a). So o
        // deslocamento confiavel (acima) ou ausencia longa liberam.
        if (diferencaRumo(novo.rumo, antigo.rumo) > 75
                && dtSeg <= 45) {
            novo.rumo = antigo.rumo;
            novo.rumosSuspeitos = antigo.rumosSuspeitos + 1;
            return;
        }
        novo.rumosSuspeitos = 0;
    }

    RespostaHttp baixarResposta(String url, int timeoutMs) throws Exception {
        return baixarResposta(url, timeoutMs, 2_000_000);
    }
    RespostaHttp baixarResposta(String url, int timeoutMs, int maxBytes) throws Exception {
        HttpURLConnection c = (HttpURLConnection) java.net.URI.create(url).toURL().openConnection();
        c.setConnectTimeout(timeoutMs);
        c.setReadTimeout(timeoutMs);
        c.setRequestProperty("User-Agent", "KevinAviao/" + VERSAO + " (Android; +https://github.com/kevin-linux-br/kevin-aviao)");
        c.setRequestProperty("Accept", "application/json");
        RespostaHttp resp = new RespostaHttp();
        try {
            resp.codigo = c.getResponseCode();
            InputStream in = resp.codigo >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                StringBuilder sb = new StringBuilder();
                // Prazo TOTAL: servidor gotejando 1 byte a cada poucos
                // segundos nunca estourava o timeout de leitura e
                // segurava a fila unica pra sempre (P2-2).
                long prazoTotal = System.currentTimeMillis() + timeoutMs + 5000L;
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    char[] buf = new char[8192];
                    int n;
                    while ((n = r.read(buf)) > 0) {
                        sb.append(buf, 0, n);
                        if (sb.length() > maxBytes)
                            throw new Exception("resposta grande demais");
                        if (System.currentTimeMillis() > prazoTotal)
                            throw new Exception("resposta demorou demais");
                    }
                }
                resp.corpo = sb.toString();
            }
        } finally { c.disconnect(); }
        return resp;
    }

    String baixar(String url, int timeoutMs) throws Exception {
        RespostaHttp resp = baixarResposta(url, timeoutMs);
        if (resp.codigo != 200) throw new Exception("HTTP " + resp.codigo);
        return resp.corpo;
    }

    List<Aviao> buscarOpenSky(double clat, double clon, int raio) throws Exception {
        double dLat = raio / 111.0;
        double dLon = raio / (111.0 * Math.max(0.2, Math.cos(Math.toRadians(clat))));
        // Caixa presa no mapa: polo/linha de data geravam lamin/lamax
        // fora de [-90,90]/[-180,180] e a fonte podia recusar tudo.
        // Cruzando +-180, a caixa larga ate a borda e as outras fontes
        // cobrem o outro lado; o filtro por raio decide quem entra.
        double lamin = Math.max(-90, clat - dLat), lamax = Math.min(90, clat + dLat);
        double lomin = Math.max(-180, clon - dLon), lomax = Math.min(180, clon + dLon);
        String url = String.format(Locale.US,
                "https://opensky-network.org/api/states/all?lamin=%.4f&lomin=%.4f&lamax=%.4f&lomax=%.4f",
                lamin, lomin, lamax, lomax);
        JSONObject j = new JSONObject(baixar(url, 7000));
        JSONArray estados = j.optJSONArray("states");
        List<Aviao> out = new ArrayList<>();
        if (estados == null) return out;
        for (int i = 0; i < estados.length() && i < 10000; i++) {
            JSONArray s = estados.optJSONArray(i);
            if (s == null || s.isNull(5) || s.isNull(6)) continue;
            Aviao a = new Aviao();
            a.id = s.optString(0, "").trim().replaceFirst("^~", "").toLowerCase(Locale.ROOT);
            a.voo = s.optString(1, "").trim().toUpperCase(Locale.ROOT);
            if (a.voo.equals("GND") || a.voo.equals("TWR")) continue; // veículo/torre, não avião
            a.callsignReal = !a.voo.isEmpty();
            if (a.voo.isEmpty()) a.voo = "sem nome"; // hex não é nome
            a.paisOrigem = s.optString(2, "");
            a.lon = s.optDouble(5); a.lat = s.optDouble(6);
            if (!posicaoValida(a.lat, a.lon)) continue;
            if (!s.isNull(3) && System.currentTimeMillis() / 1000.0 - s.optDouble(3) > 120) continue; // dado velho
            a.solo = s.optBoolean(8, false);
            if (a.voo.equals("TEST")) continue; // sinal de teste, solo ou ar: nao e aviao
            if (!s.isNull(7)) a.altM = s.optDouble(7);
            else if (!s.isNull(13)) a.altM = s.optDouble(13);
            if (!s.isNull(9)) a.velKmh = s.optDouble(9) * 3.6;
            if (!s.isNull(10)) a.rumo = s.optDouble(10);
            if (!s.isNull(11)) a.taxaVerticalFtMin = s.optDouble(11) * 196.85;
            if (s.length() > 14 && !s.isNull(14)) a.squawk = s.optString(14, "").trim();
            a.posEmMs = !s.isNull(3) ? (long) (s.optDouble(3) * 1000)
                    : System.currentTimeMillis();
            completar(a, clat, clon);
            if (a.distKm <= raio) out.add(a);
        }
        ordenar(out);
        return out.size() > 400 ? new ArrayList<>(out.subList(0, 400)) : out;
    }

    List<Aviao> buscarAdsbLol(double clat, double clon, int raio) throws Exception {
        int nm = (int) Math.ceil(raio / 1.852);
        String url = String.format(Locale.US, "https://api.adsb.lol/v2/point/%.4f/%.4f/%d", clat, clon, nm);
        return buscarFormatoAc(url, clat, clon, raio);
    }

    // adsb.fi open data (terceira fonte, sem chave): endpoint público v3,
    // raio em milhas náuticas até 250 NM, formato compatível com
    // ADS-B Exchange v2 (ac[] igual ao da adsb.lol). Limite público de
    // 1 pedido por segundo, uso pessoal e não comercial, com crédito à
    // adsb.fi (https://adsb.fi) nos créditos do app.
    List<Aviao> buscarAdsbFi(double clat, double clon, int raio) throws Exception {
        long esperaMs = 1100 - (System.currentTimeMillis() - ultimaChamadaAdsbFiEm);
        if (esperaMs > 0) Thread.sleep(esperaMs);
        ultimaChamadaAdsbFiEm = System.currentTimeMillis();
        int nm = Math.min(250, (int) Math.ceil(raio / 1.852));
        String url = String.format(Locale.US,
                "https://opendata.adsb.fi/api/v3/lat/%.4f/lon/%.4f/dist/%d",
                clat, clon, nm);
        return buscarFormatoAc(url, clat, clon, raio);
    }

    // Parser comum das fontes no formato ac[] (adsb.lol e adsb.fi):
    // distância/rumo calculados aqui, filtro pelo raio e ordem por
    // distância, igual nas duas.
    List<Aviao> buscarFormatoAc(String url, double clat, double clon, int raio) throws Exception {
        JSONObject j = new JSONObject(baixar(url, 12000));
        long agoraFonte = j.optLong("now", System.currentTimeMillis());
        JSONArray ac = j.optJSONArray("ac");
        List<Aviao> out = new ArrayList<>();
        if (ac == null) return out;
        for (int i = 0; i < ac.length() && i < 10000; i++) {
            JSONObject o = ac.optJSONObject(i);
            if (o == null || !o.has("lat") || !o.has("lon")) continue;
            Aviao a = new Aviao();
            a.id = o.optString("hex", "").trim().replaceFirst("^~", "").toLowerCase(Locale.ROOT);
            a.voo = o.optString("flight", "").trim().toUpperCase(Locale.ROOT);
            a.callsignReal = !a.voo.isEmpty();
            a.registro = o.optString("r", "").trim();
            a.tipo = o.optString("t", "").trim();
            // GND/TWR = veículo de solo/torre do aeroporto, não é avião
            // (era o "Tóquio só com GND/TWR" da madrugada de lá).
            if (a.tipo.equals("GND") || a.tipo.equals("TWR")
                    || a.voo.equals("GND") || a.voo.equals("TWR")) continue;
            if (a.voo.equals("TEST") || a.tipo.equals("TEST")) continue; // teste, solo ou ar
            if (o.optDouble("seen_pos", 0) > 120) continue; // posição velha demais
            if (a.voo.isEmpty()) a.voo = !a.registro.isEmpty() ? a.registro : "sem nome";
            a.lat = o.optDouble("lat"); a.lon = o.optDouble("lon");
            if (!posicaoValida(a.lat, a.lon)) continue;
            Object alt = o.opt("alt_baro");
            if (alt instanceof Number) a.altM = ((Number) alt).doubleValue() * 0.3048;
            else if ("ground".equals(String.valueOf(alt))) { a.solo = true; a.altM = 0; }
            if (o.has("gs")) a.velKmh = o.optDouble("gs") * 1.852;
            if (o.has("track")) a.rumo = o.optDouble("track");
            // Nariz (heading) separado do caminho (track): parado ou
            // taxiando devagar o track oscila/opõe; o nariz é estável.
            if (o.has("true_heading")) a.rumoNariz = o.optDouble("true_heading");
            else if (o.has("mag_heading")) a.rumoNariz = o.optDouble("mag_heading");
            if (a.rumo < 0 && a.rumoNariz >= 0) a.rumo = a.rumoNariz;
            if (a.rumoNariz >= 0 && a.velKmh >= 0 && a.velKmh < 25)
                a.rumo = a.rumoNariz;
            if (o.has("baro_rate")) a.taxaVerticalFtMin = o.optDouble("baro_rate");
            else if (o.has("geom_rate")) a.taxaVerticalFtMin = o.optDouble("geom_rate");
            a.squawk = o.optString("squawk", "").trim();
            a.militar = (o.optInt("dbFlags", 0) & 1) != 0;
            // O que o piloto selecionou + ar la em cima (readsb).
            if (o.has("nav_altitude_mcp") && !o.isNull("nav_altitude_mcp"))
                a.navAltM = o.optDouble("nav_altitude_mcp") * 0.3048;
            else if (o.has("nav_altitude_fms") && !o.isNull("nav_altitude_fms"))
                a.navAltM = o.optDouble("nav_altitude_fms") * 0.3048;
            if (o.has("nav_heading") && !o.isNull("nav_heading"))
                a.navRumo = o.optDouble("nav_heading");
            JSONArray modos = o.optJSONArray("nav_modes");
            if (modos != null) {
                StringBuilder mb = new StringBuilder();
                for (int mi = 0; mi < modos.length() && mi < 8; mi++) {
                    String mm = modos.optString(mi, "").trim();
                    if (!mm.isEmpty()) { if (mb.length() > 0) mb.append(","); mb.append(mm); }
                }
                a.navModos = mb.toString();
            }
            if (o.has("ias") && !o.isNull("ias")) a.iasKmh = o.optDouble("ias") * 1.852;
            if (o.has("tas") && !o.isNull("tas")) a.tasKmh = o.optDouble("tas") * 1.852;
            if (o.has("mach") && !o.isNull("mach")) a.mach = o.optDouble("mach");
            if (o.has("oat") && !o.isNull("oat")) a.oatC = o.optDouble("oat");
            if (o.has("wd") && !o.isNull("wd")) a.ventoDir = o.optDouble("wd");
            if (o.has("ws") && !o.isNull("ws")) a.ventoKmh = o.optDouble("ws") * 1.852;
            a.categoria = o.optString("category", "").trim().toUpperCase(Locale.ROOT);
            a.posEmMs = agoraFonte - (long) (o.optDouble("seen_pos", 0) * 1000);
            completar(a, clat, clon);
            if (a.distKm <= raio) out.add(a);
        }
        ordenar(out);
        return out.size() > 400 ? new ArrayList<>(out.subList(0, 400)) : out;
    }

    static boolean posicaoValida(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon)
                && lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180
                && !(lat == 0 && lon == 0);
    }
    void completar(Aviao a, double clat, double clon) {
        // Saneamento unico: NaN/infinito/absurdo da fonte vira
        // "desconhecido", nunca numero gigante na tela (P2-3).
        if (!Double.isFinite(a.velKmh) || a.velKmh < 0 || a.velKmh > 2200) a.velKmh = -1;
        if (!Double.isFinite(a.altM) || a.altM < -500 || a.altM > 20000) a.altM = a.solo ? 0 : -1;
        if (!Double.isFinite(a.rumo)) a.rumo = -1;
        else if (a.rumo >= 0) a.rumo = ((a.rumo % 360) + 360) % 360;
        if (!Double.isFinite(a.rumoNariz)) a.rumoNariz = -1;
        else if (a.rumoNariz >= 0) a.rumoNariz = ((a.rumoNariz % 360) + 360) % 360;
        if (!Double.isFinite(a.taxaVerticalFtMin)
                || Math.abs(a.taxaVerticalFtMin) > 10000) a.taxaVerticalFtMin = Double.NaN;
        if (a.squawk == null || !a.squawk.matches("[0-7]{4}")) a.squawk = "";
        if (!Double.isFinite(a.navAltM) || a.navAltM < 0 || a.navAltM > 20000) a.navAltM = Double.NaN;
        if (!Double.isFinite(a.navRumo)) a.navRumo = Double.NaN;
        else a.navRumo = ((a.navRumo % 360) + 360) % 360;
        if (!Double.isFinite(a.iasKmh) || a.iasKmh < 0 || a.iasKmh > 2200) a.iasKmh = Double.NaN;
        if (!Double.isFinite(a.tasKmh) || a.tasKmh < 0 || a.tasKmh > 2200) a.tasKmh = Double.NaN;
        if (!Double.isFinite(a.mach) || a.mach < 0 || a.mach > 3) a.mach = Double.NaN;
        if (!Double.isFinite(a.oatC) || a.oatC < -100 || a.oatC > 60) a.oatC = Double.NaN;
        if (!Double.isFinite(a.ventoDir)) a.ventoDir = Double.NaN;
        else a.ventoDir = ((a.ventoDir % 360) + 360) % 360;
        if (!Double.isFinite(a.ventoKmh) || a.ventoKmh < 0 || a.ventoKmh > 600) a.ventoKmh = Double.NaN;
        if (a.navModos == null) a.navModos = "";
        if (a.categoria == null || !a.categoria.matches("[A-D][0-7]")) a.categoria = "";
        long agoraMs = System.currentTimeMillis();
        if (a.posEmMs <= 0 || a.posEmMs > agoraMs + 60000) a.posEmMs = agoraMs;
        // FAB/Esquadrao sem dbFlags tambem e militar (laranja/estrela).
        String vUp = a.voo == null ? "" : a.voo.toUpperCase(Locale.ROOT);
        if (vUp.startsWith("FAB") || vUp.startsWith("BRS")
                || vUp.startsWith("GUARA") || vUp.startsWith("PIONE")) a.militar = true;
        a.distKm = distanciaKm(clat, clon, a.lat, a.lon);
        if (!Double.isFinite(a.distKm)) a.distKm = 1e9;
        a.rumoDeMim = rumoGraus(clat, clon, a.lat, a.lon);
        if (!Double.isFinite(a.rumoDeMim)) a.rumoDeMim = 0;
    }
    void ordenar(List<Aviao> l) {
        Collections.sort(l, (x, y) -> Double.compare(x.distKm, y.distKm));
    }

    // Regex compilada uma vez: matches() compilava o padrão a cada
    // cartão, a cada atualização da lista.
    static final java.util.regex.Pattern PADRAO_VOO_ROTA =
            java.util.regex.Pattern.compile("^[A-Z]{3}[0-9][0-9A-Z]{0,4}$");
    boolean vooElegivelParaRota(Aviao a) {
        return a != null && a.callsignReal
                && PADRAO_VOO_ROTA.matcher(a.voo).matches();
    }

    // Prepara rotas fora da tela: aplica cache (texto já pronto) e
    // devolve quem precisa consultar (máx. 6). A tela só dispara as
    // consultas e pinta. ficouFila[0]=1 se sobrou pra próxima rodada.
    List<Aviao> prepararRotasForaDaTela(List<Aviao> listaNova, String chaveSel,
                                        int limite, int[] ficouFila) {
        List<Aviao> consultar = new ArrayList<>();
        if (exemplo) return consultar;
        List<Aviao> ordem = new ArrayList<>();
        if (chaveSel != null) for (Aviao a : listaNova)
            if (a.chave().equals(chaveSel)) { ordem.add(a); break; }
        int naJanela = Math.min(limite, listaNova.size());
        for (int i = 0; i < naJanela; i++) {
            Aviao a = listaNova.get(i);
            if (!ordem.contains(a)) ordem.add(a);
        }
        long agora = System.currentTimeMillis();
        for (Aviao a : ordem) {
            if (!vooElegivelParaRota(a)) continue;
            RotaCache cache = cacheRotas.get(a.voo);
            if (cache != null && agora < cache.expiraEm) {
                aplicarRota(a, cache);
                continue;
            }
            if (rotasEmConsulta.contains(a.voo)) {
                if (a.rotaEstado != ROTA_ACHADA) a.rotaEstado = ROTA_PROCURANDO;
                continue;
            }
            if (consultar.size() < 6) consultar.add(a);
            else {
                if (a.rotaEstado != ROTA_ACHADA) a.rotaEstado = ROTA_PROCURANDO;
                ficouFila[0] = 1;
            }
        }
        return consultar;
    }

    void prepararRotas() {
        if (exemplo) return;
        // Rota automática na lista, sem toque (como era antes), mas sem
        // travar: selecionado e mais perto primeiro, cache aplicado em
        // todos, no máximo 6 consultas novas por rodada (fila de 3 em
        // paralelo) e o resto entra na rodada seguinte, agrupado.
        // Pintura das respostas também é agrupada e espera a rolagem.
        List<Aviao> ordem = new ArrayList<>();
        if (selecionado != null) ordem.add(selecionado);
        // Só janela renderizada: consultar rota de 100 aviões fora da
        // tela enchia a fila e a pintura. Expandiu, prepara os novos.
        int naJanela = Math.min(limiteCartoes, avioes.size());
        for (int i = 0; i < naJanela; i++) {
            Aviao a = avioes.get(i);
            if (a != selecionado) ordem.add(a);
        }
        int novasConsultas = 0;
        boolean ficouFila = false;
        long agora = System.currentTimeMillis();
        for (Aviao a : ordem) {
            if (!vooElegivelParaRota(a)) continue;
            RotaCache cache = cacheRotas.get(a.voo);
            if (cache != null && agora < cache.expiraEm) {
                aplicarRota(a, cache);
                continue;
            }
            if (rotasEmConsulta.contains(a.voo)) {
                if (a.rotaEstado != ROTA_ACHADA) a.rotaEstado = ROTA_PROCURANDO;
                continue;
            }
            if (novasConsultas < 6) {
                if (consultarRota(a)) novasConsultas++;
            } else {
                if (a.rotaEstado != ROTA_ACHADA) a.rotaEstado = ROTA_PROCURANDO;
                ficouFila = true;
            }
        }
        if (ficouFila && !filaRotasAgendada) {
            filaRotasAgendada = true;
            filaRotasRunnable = () -> {
                filaRotasAgendada = false;
                try { prepararRotas(); }
                catch (Throwable t) { /* próxima busca tenta de novo */ }
            };
            handler.postDelayed(filaRotasRunnable, 1500);
        }
    }

    boolean consultarRota(Aviao a) {
        if (!vooElegivelParaRota(a) || !rotasEmConsulta.add(a.voo)) return false;
        if (a.rotaEstado != ROTA_ACHADA) a.rotaEstado = ROTA_PROCURANDO;
        final String voo = a.voo;
        final double lat = a.lat, lon = a.lon, rumo = a.rumo;
        final boolean solo = a.solo;
        try {
            rotaExec.execute(() -> {
                RotaCache resultado;
                try {
                    // Consulta que nasceu velha (aviao saiu da tela e
                    // nao e o selecionado) nao gasta rede.
                    boolean relevante = selecionado != null && voo.equals(selecionado.voo);
                    if (!relevante) for (Aviao atual : new ArrayList<>(avioes))
                        if (voo.equals(atual.voo)) { relevante = true; break; }
                    resultado = relevante ? buscarRota(voo, lat, lon, rumo, solo) : null;
                } catch (Throwable e) {
                    resultado = new RotaCache();
                    resultado.estadoSemRota = ROTA_ERRO;
                    resultado.expiraEm = System.currentTimeMillis() + 5 * 60 * 1000L;
                } finally {
                    // Finally sempre: Error nao deixa voo "procurando
                    // rota" pela sessao inteira (P1-1).
                    rotasEmConsulta.remove(voo);
                }
                if (resultado == null) return;
                cacheRotas.put(voo, resultado);
                limitarCache(cacheRotas, 600);
                final RotaCache fim = resultado;
                postSeguro(() -> {
                  try {
                    boolean mudou = false;
                    for (Aviao atual : avioes) {
                        if (voo.equals(atual.voo)) {
                            String antes = atual.rotaEstado + "|" + atual.rotaTexto;
                            aplicarRota(atual, fim);
                            String depois = atual.rotaEstado + "|" + atual.rotaTexto;
                            if (!antes.equals(depois)) mudou = true;
                        }
                    }
                    if (mudou && !exemplo && !refreshRotaAgendado) {
                        refreshRotaAgendado = true;
                        refreshRotaRunnable = () -> {
                            refreshRotaAgendado = false;
                            if (rolandoAgora()) {
                                atualizacaoPendente = true;
                            } else {
                                atualizarTextosLista();
                                mostrarDetalhe();
                            }
                            if (selecionado != null) prepararClima(selecionado);
                        };
                        handler.postDelayed(refreshRotaRunnable, 300);
                    }
                  } catch (Throwable t) {
                    // rota que chegou não derruba a tela
                  }
                });
            });
            return true;
        } catch (RejectedExecutionException e) {
            rotasEmConsulta.remove(voo);
            return false;
        }
    }

    RotaCache buscarRota(String voo, double lat, double lon, double rumo, boolean solo) {
        RotaCache resultado = new RotaCache();
        boolean houveErro = false;

        try {
            CandidatoRota vrs = buscarRotaVrs(voo);
            if (vrs != null) {
                resultado.candidatos.add(vrs);
                if (rotaCombina(vrs, lat, lon, rumo, solo)) {
                    if (faltaPaisOuNomeAeroporto(vrs)) {
                        try {
                            CandidatoRota complemento = buscarRotaAdsbdb(voo);
                            if (complemento != null) completarDadosAeroportos(vrs, complemento);
                        } catch (Exception ignored) {
                            // A rota VRS continua válida mesmo sem o complemento.
                        }
                    }
                    resultado.expiraEm = System.currentTimeMillis() + 2 * 60 * 60 * 1000L;
                    return resultado;
                }
            }
        } catch (Exception e) {
            houveErro = true;
        }

        try {
            CandidatoRota adsbdb = buscarRotaAdsbdb(voo);
            if (adsbdb != null) resultado.candidatos.add(adsbdb);
        } catch (Exception e) {
            houveErro = true;
        }

        if (!resultado.candidatos.isEmpty()) {
            resultado.expiraEm = System.currentTimeMillis() + 2 * 60 * 60 * 1000L;
        } else if (houveErro) {
            resultado.estadoSemRota = ROTA_ERRO;
            resultado.expiraEm = System.currentTimeMillis() + 5 * 60 * 1000L;
        } else {
            resultado.estadoSemRota = ROTA_NAO_ACHADA;
            resultado.expiraEm = System.currentTimeMillis() + 20 * 60 * 1000L;
        }
        return resultado;
    }

    CandidatoRota buscarRotaVrs(String voo) throws Exception {
        String prefixo = voo.substring(0, 2);
        String url = "https://vrs-standing-data.adsb.lol/routes/" + prefixo + "/" + voo + ".json";
        RespostaHttp resp = baixarResposta(url, 6000);
        if (resp.codigo == 404) return null;
        if (resp.codigo != 200) throw new Exception("HTTP " + resp.codigo);
        JSONObject j = new JSONObject(resp.corpo);
        CandidatoRota candidato = new CandidatoRota();
        candidato.fonte = "VRS standing data via adsb.lol";
        JSONArray aeroportos = j.optJSONArray("_airports");
        if (aeroportos != null) {
            for (int i = 0; i < aeroportos.length() && candidato.aeroportos.size() < 8; i++) {
                JSONObject o = aeroportos.optJSONObject(i);
                if (o == null) continue;
                Aeroporto ap = new Aeroporto();
                ap.nome = primeiroTexto(o, "name", "airport_name", "airportName");
                ap.cidade = primeiroTexto(o, "location", "municipality", "city");
                ap.iata = o.optString("iata", "").trim().toUpperCase(Locale.ROOT);
                ap.icao = o.optString("icao", "").trim().toUpperCase(Locale.ROOT);
                preencherPais(ap, o);
                if (o.has("lat")) ap.lat = o.optDouble("lat", Double.NaN);
                if (o.has("lon")) ap.lon = o.optDouble("lon", Double.NaN);
                if (!ap.nome.isEmpty() || !ap.cidade.isEmpty() || !ap.iata.isEmpty() || !ap.icao.isEmpty())
                    candidato.aeroportos.add(ap);
            }
        }
        if (candidato.aeroportos.size() < 2) {
            candidato.aeroportos.clear();
            String codigos = j.optString("_airport_codes_iata", "").trim();
            if (codigos.isEmpty()) codigos = j.optString("airport_codes", "").trim();
            if (!codigos.isEmpty()) {
                for (String codigo : codigos.split("-")) {
                    if (candidato.aeroportos.size() >= 8) break;
                    String c = codigo.trim().toUpperCase(Locale.ROOT);
                    if (c.isEmpty()) continue;
                    Aeroporto ap = new Aeroporto();
                    ap.nome = c;
                    if (c.length() == 3) ap.iata = c; else ap.icao = c;
                    candidato.aeroportos.add(ap);
                }
            }
        }
        return candidato.aeroportos.size() >= 2 ? candidato : null;
    }

    CandidatoRota buscarRotaAdsbdb(String voo) throws Exception {
        String url = "https://api.adsbdb.com/v0/callsign/" + voo;
        RespostaHttp resp = baixarResposta(url, 6000);
        if (resp.codigo == 404) return null;
        if (resp.codigo != 200) throw new Exception("HTTP " + resp.codigo);
        JSONObject j = new JSONObject(resp.corpo);
        JSONObject resposta = j.optJSONObject("response");
        if (resposta == null) return null;
        JSONObject rota = resposta.optJSONObject("flightroute");
        if (rota == null) return null;
        CandidatoRota candidato = new CandidatoRota();
        candidato.fonte = "adsbdb";
        adicionarAeroportoAdsbdb(candidato, rota.optJSONObject("origin"));
        Object meio = rota.opt("midpoint");
        if (meio instanceof JSONObject) {
            adicionarAeroportoAdsbdb(candidato, (JSONObject) meio);
        } else if (meio instanceof JSONArray) {
            JSONArray meios = (JSONArray) meio;
            for (int i = 0; i < meios.length() && candidato.aeroportos.size() < 7; i++)
                adicionarAeroportoAdsbdb(candidato, meios.optJSONObject(i));
        }
        adicionarAeroportoAdsbdb(candidato, rota.optJSONObject("destination"));
        return candidato.aeroportos.size() >= 2 ? candidato : null;
    }

    void adicionarAeroportoAdsbdb(CandidatoRota candidato, JSONObject o) {
        if (o == null || candidato.aeroportos.size() >= 8) return;
        Aeroporto ap = new Aeroporto();
        ap.nome = primeiroTexto(o, "name", "airport_name", "airportName");
        ap.cidade = primeiroTexto(o, "municipality", "location", "city");
        ap.iata = o.optString("iata_code", o.optString("iata", "")).trim().toUpperCase(Locale.ROOT);
        ap.icao = o.optString("icao_code", o.optString("icao", "")).trim().toUpperCase(Locale.ROOT);
        preencherPais(ap, o);
        if (o.has("latitude")) ap.lat = o.optDouble("latitude", Double.NaN);
        else if (o.has("lat")) ap.lat = o.optDouble("lat", Double.NaN);
        if (o.has("longitude")) ap.lon = o.optDouble("longitude", Double.NaN);
        else if (o.has("lon")) ap.lon = o.optDouble("lon", Double.NaN);
        if (!ap.nome.isEmpty() || !ap.cidade.isEmpty() || !ap.iata.isEmpty() || !ap.icao.isEmpty())
            candidato.aeroportos.add(ap);
    }


    void preencherPais(Aeroporto ap, JSONObject o) {
        ap.pais = primeiroTexto(o, "country_name", "country", "countryName");
        ap.paisIso = primeiroTexto(o, "country_iso_name", "country_iso2", "country_iso",
                "country_code", "countryIso", "iso_country").toUpperCase(Locale.ROOT);
        // Alguns registros trazem o código ISO no próprio campo country.
        if (ap.paisIso.isEmpty() && ap.pais.length() == 2) {
            ap.paisIso = ap.pais.toUpperCase(Locale.ROOT);
            ap.pais = "";
        }
        if (ap.paisIso.length() != 2) ap.paisIso = "";
    }

    String primeiroTexto(JSONObject o, String... chaves) {
        for (String chave : chaves) {
            String valor = o.optString(chave, "").trim();
            if (!valor.isEmpty() && !"null".equalsIgnoreCase(valor)) return valor;
        }
        return "";
    }

    boolean faltaPaisOuNomeAeroporto(CandidatoRota candidato) {
        for (Aeroporto ap : candidato.aeroportos)
            if (paisPortugues(ap).isEmpty() || nomeAeroportoPortugues(ap).isEmpty())
                return true;
        return false;
    }

    void completarDadosAeroportos(CandidatoRota destino, CandidatoRota fonte) {
        for (Aeroporto ap : destino.aeroportos) {
            for (Aeroporto outro : fonte.aeroportos) {
                boolean mesmo = (!ap.iata.isEmpty() && ap.iata.equals(outro.iata))
                        || (!ap.icao.isEmpty() && ap.icao.equals(outro.icao));
                if (!mesmo) continue;
                if (paisPortugues(ap).isEmpty()) {
                    ap.pais = outro.pais;
                    ap.paisIso = outro.paisIso;
                }
                // Só completa com o nome que a outra fonte realmente informou.
                if (nomeAeroportoPortugues(ap).isEmpty()
                        && !nomeAeroportoPortugues(outro).isEmpty())
                    ap.nome = outro.nome;
                if (ap.cidade.isEmpty()) ap.cidade = outro.cidade;
                if (ap.iata.isEmpty()) ap.iata = outro.iata;
                if (ap.icao.isEmpty()) ap.icao = outro.icao;
                if (Double.isNaN(ap.lat)) ap.lat = outro.lat;
                if (Double.isNaN(ap.lon)) ap.lon = outro.lon;
                break;
            }
        }
    }

    String paisPortugues(Aeroporto ap) {
        if (ap.paisIso.length() == 2) {
            String nome = new Locale.Builder().setRegion(ap.paisIso).build()
                    .getDisplayCountry(Locale.forLanguageTag("pt-BR")).trim();
            if (!nome.isEmpty() && !nome.equalsIgnoreCase(ap.paisIso)) return nome;
        }
        String traduzido = traduzirPais(ap.pais);
        if (!traduzido.isEmpty()) return traduzido;
        return paisPorCodigoAeroporto(ap);
    }

    String traduzirPais(String pais) {
        if (pais == null) return "";
        switch (pais.trim().toLowerCase(Locale.ROOT)) {
            case "brazil": return "Brasil";
            case "argentina": return "Argentina";
            case "south africa": return "África do Sul";
            case "united states": case "united states of america": case "usa": return "Estados Unidos";
            case "united kingdom": case "great britain": return "Reino Unido";
            case "france": return "França";
            case "spain": return "Espanha";
            case "portugal": return "Portugal";
            case "italy": return "Itália";
            case "germany": return "Alemanha";
            case "netherlands": return "Países Baixos";
            case "belgium": return "Bélgica";
            case "switzerland": return "Suíça";
            case "austria": return "Áustria";
            case "denmark": return "Dinamarca";
            case "norway": return "Noruega";
            case "sweden": return "Suécia";
            case "finland": return "Finlândia";
            case "ireland": return "Irlanda";
            case "poland": return "Polônia";
            case "czech republic": case "czechia": return "Tchéquia";
            case "hungary": return "Hungria";
            case "romania": return "Romênia";
            case "bulgaria": return "Bulgária";
            case "greece": return "Grécia";
            case "turkey": case "türkiye": return "Turquia";
            case "russia": case "russian federation": return "Rússia";
            case "ukraine": return "Ucrânia";
            case "united arab emirates": return "Emirados Árabes Unidos";
            case "qatar": return "Catar";
            case "saudi arabia": return "Arábia Saudita";
            case "israel": return "Israel";
            case "egypt": return "Egito";
            case "morocco": return "Marrocos";
            case "algeria": return "Argélia";
            case "tunisia": return "Tunísia";
            case "libya": return "Líbia";
            case "angola": return "Angola";
            case "mozambique": return "Moçambique";
            case "namibia": return "Namíbia";
            case "botswana": return "Botsuana";
            case "zambia": return "Zâmbia";
            case "tanzania": return "Tanzânia";
            case "kenya": return "Quênia";
            case "ethiopia": return "Etiópia";
            case "nigeria": return "Nigéria";
            case "ghana": return "Gana";
            case "senegal": return "Senegal";
            case "chile": return "Chile";
            case "peru": return "Peru";
            case "colombia": return "Colômbia";
            case "ecuador": return "Equador";
            case "bolivia": return "Bolívia";
            case "paraguay": return "Paraguai";
            case "uruguay": return "Uruguai";
            case "venezuela": return "Venezuela";
            case "guyana": return "Guiana";
            case "suriname": return "Suriname";
            case "french guiana": return "Guiana Francesa";
            case "panama": return "Panamá";
            case "costa rica": return "Costa Rica";
            case "mexico": return "México";
            case "cuba": return "Cuba";
            case "dominican republic": return "República Dominicana";
            case "haiti": return "Haiti";
            case "jamaica": return "Jamaica";
            case "bahamas": return "Bahamas";
            case "canada": return "Canadá";
            case "japan": return "Japão";
            case "south korea": case "korea, republic of": return "Coreia do Sul";
            case "china": return "China";
            case "hong kong": return "Hong Kong";
            case "taiwan": return "Taiwan";
            case "thailand": return "Tailândia";
            case "vietnam": case "viet nam": return "Vietnã";
            case "malaysia": return "Malásia";
            case "singapore": return "Singapura";
            case "indonesia": return "Indonésia";
            case "philippines": return "Filipinas";
            case "india": return "Índia";
            case "pakistan": return "Paquistão";
            case "sri lanka": return "Sri Lanka";
            case "bangladesh": return "Bangladesh";
            case "nepal": return "Nepal";
            case "australia": return "Austrália";
            case "new zealand": return "Nova Zelândia";
            default: return pais.trim();
        }
    }

    String paisPorCodigoAeroporto(Aeroporto ap) {
        // Reserva quando a fonte não manda o país: prefixo ICAO do aeroporto.
        String icao = ap.icao == null ? "" : ap.icao.toUpperCase(Locale.ROOT);
        if (icao.length() >= 2) {
            String p2 = icao.substring(0, 2);
            switch (p2) {
                case "SA": return "Argentina";
                case "SB": case "SD": case "SI": case "SJ": case "SN": case "SS": case "SW": return "Brasil";
                case "SC": return "Chile";
                case "SE": return "Equador";
                case "SG": return "Paraguai";
                case "SK": return "Colômbia";
                case "SL": return "Bolívia";
                case "SM": return "Suriname";
                case "SO": return "Guiana Francesa";
                case "SP": return "Peru";
                case "SU": return "Uruguai";
                case "SV": return "Venezuela";
                case "SY": return "Guiana";
                case "MP": return "Panamá";
                case "MR": return "Costa Rica";
                case "MG": return "Guatemala";
                case "MH": return "Honduras";
                case "MN": return "Nicarágua";
                case "MS": return "El Salvador";
                case "MM": return "México";
                case "MU": return "Cuba";
                case "MD": return "República Dominicana";
                case "MT": return "Haiti";
                case "MK": return "Jamaica";
                case "MY": return "Bahamas";
                case "EG": return "Reino Unido";
                case "EI": return "Irlanda";
                case "LF": return "França";
                case "LE": return "Espanha";
                case "LP": return "Portugal";
                case "LI": return "Itália";
                case "ED": case "ET": return "Alemanha";
                case "EH": return "Países Baixos";
                case "EB": return "Bélgica";
                case "LS": return "Suíça";
                case "LO": return "Áustria";
                case "EK": return "Dinamarca";
                case "EN": return "Noruega";
                case "ES": return "Suécia";
                case "EF": return "Finlândia";
                case "EP": return "Polônia";
                case "LK": return "Tchéquia";
                case "LH": return "Hungria";
                case "LR": return "Romênia";
                case "LB": return "Bulgária";
                case "LG": return "Grécia";
                case "LT": return "Turquia";
                case "UU": return "Rússia";
                case "UK": return "Ucrânia";
                case "OM": return "Emirados Árabes Unidos";
                case "OT": return "Catar";
                case "OE": return "Arábia Saudita";
                case "LL": return "Israel";
                case "HE": return "Egito";
                case "FA": return "África do Sul";
                case "FY": return "Namíbia";
                case "FB": return "Botsuana";
                case "FQ": return "Moçambique";
                case "FL": return "Zâmbia";
                case "FZ": return "RD Congo";
                case "FN": return "Angola";
                case "HT": return "Tanzânia";
                case "HK": return "Quênia";
                case "HA": return "Etiópia";
                case "DN": return "Nigéria";
                case "DG": return "Gana";
                case "DI": return "Costa do Marfim";
                case "GO": return "Senegal";
                case "GM": return "Marrocos";
                case "DA": return "Argélia";
                case "DT": return "Tunísia";
                case "HL": return "Líbia";
                case "RJ": case "RO": return "Japão";
                case "RK": return "Coreia do Sul";
                case "ZB": case "ZG": case "ZH": case "ZJ": case "ZL": case "ZP":
                case "ZS": case "ZU": case "ZW": return "China";
                case "VH": return "Hong Kong";
                case "RC": return "Taiwan";
                case "VT": return "Tailândia";
                case "VV": return "Vietnã";
                case "WM": return "Malásia";
                case "WS": return "Singapura";
                case "WI": case "WA": return "Indonésia";
                case "RP": return "Filipinas";
                case "VA": case "VE": case "VI": case "VO": return "Índia";
                case "OP": return "Paquistão";
                case "VC": return "Sri Lanka";
                case "VG": return "Bangladesh";
                case "VN": return "Nepal";
                case "NZ": return "Nova Zelândia";
                default: break;
            }
            if (icao.startsWith("K")) return "Estados Unidos";
            if (icao.startsWith("C")) return "Canadá";
            if (icao.startsWith("Y")) return "Austrália";
        }
        // Exemplos que motivaram a melhoria e aeroportos frequentes sem ICAO na fonte.
        switch (ap.iata == null ? "" : ap.iata.toUpperCase(Locale.ROOT)) {
            case "FTE": case "EZE": case "AEP": case "COR": case "MDZ": return "Argentina";
            case "CPT": case "JNB": case "DUR": return "África do Sul";
            case "GRU": case "GIG": case "BSB": case "CGH": case "SDU": return "Brasil";
            default: return "";
        }
    }

    boolean rotaCombina(CandidatoRota candidato, double lat, double lon, double rumo, boolean solo) {
        if (candidato == null || candidato.aeroportos.size() < 2) return false;
        boolean temCoordenadas = false;
        for (Aeroporto ap : candidato.aeroportos) {
            if (!Double.isNaN(ap.lat) && !Double.isNaN(ap.lon)) {
                temCoordenadas = true;
                if (solo && distanciaKm(lat, lon, ap.lat, ap.lon) <= 25) return true;
            }
        }
        if (!temCoordenadas) return true;
        if (solo) return false;

        for (int i = 0; i + 1 < candidato.aeroportos.size(); i++) {
            Aeroporto origem = candidato.aeroportos.get(i);
            Aeroporto destino = candidato.aeroportos.get(i + 1);
            if (Double.isNaN(origem.lat) || Double.isNaN(origem.lon)
                    || Double.isNaN(destino.lat) || Double.isNaN(destino.lon)) continue;
            double dRota = distanciaKm(origem.lat, origem.lon, destino.lat, destino.lon);
            double dOrigem = distanciaKm(lat, lon, origem.lat, origem.lon);
            double dDestino = distanciaKm(lat, lon, destino.lat, destino.lon);
            double excesso = dOrigem + dDestino - dRota;
            double limiteExcesso = Math.max(120, dRota * 0.25);
            double limitePonta = dRota + Math.max(150, dRota * 0.20);
            if (excesso > limiteExcesso || dOrigem > limitePonta || dDestino > limitePonta)
                continue;
            if (rumo >= 0 && dOrigem > 150 && dDestino > 150) {
                double rumoDestino = rumoGraus(lat, lon, destino.lat, destino.lon);
                double diferenca = Math.abs((rumo - rumoDestino + 540) % 360 - 180);
                if (diferenca > 150) continue;
            }
            return true;
        }
        return false;
    }

    // Rota em loop (Nova York -> Raleigh -> Nova York) ou aeroporto
    // repetido nao e rota certa: nao mostra como certa (2.32).
    boolean rotaContraditoria(CandidatoRota c) {
        java.util.Set<String> vistos = new java.util.HashSet<>();
        for (Aeroporto ap : c.aeroportos) {
            String cod = !ap.icao.isEmpty() ? ap.icao : ap.iata;
            if (cod.isEmpty()) continue;
            if (!vistos.add(cod.toUpperCase(Locale.ROOT))) return true;
        }
        return false;
    }
    void aplicarRota(Aviao a, RotaCache cache) {
        // Mesmo cache, avião mal se mexeu (<50 km): rota e textos já
        // estão aplicados, não regenera nada. Era trabalho repetido a
        // cada busca/fila de rotas, na thread da tela.
        if (a.rotaCacheAplicado == cache
                && !Double.isNaN(a.rotaAplicadaLat)
                && distanciaKm(a.rotaAplicadaLat, a.rotaAplicadaLon, a.lat, a.lon) < 50)
            return;
        a.rotaCacheAplicado = cache;
        a.rotaAplicadaLat = a.lat; a.rotaAplicadaLon = a.lon;
        a.rotaIncompativel = false;
        for (CandidatoRota candidato : cache.candidatos) {
            if (rotaContraditoria(candidato)) continue;
            if (rotaCombina(candidato, a.lat, a.lon, a.rumo, a.solo)) {
                a.rotaEstado = ROTA_ACHADA;
                if (cache.candidatoCache != candidato || cache.textoCache == null) {
                    cache.candidatoCache = candidato;
                    cache.textoCache = textoRota(candidato);
                    cache.detalheCache = detalheRota(candidato);
                }
                a.rotaTexto = cache.textoCache;
                a.rotaDetalhe = cache.detalheCache;
                a.rotaAeroportos = new ArrayList<>(candidato.aeroportos);
                return;
            }
        }
        a.rotaTexto = "";
        a.rotaDetalhe = "";
        a.rotaAeroportos = new ArrayList<>();
        if (!cache.candidatos.isEmpty()) {
            a.rotaEstado = ROTA_NAO_ACHADA;
            a.rotaIncompativel = true;
        } else {
            a.rotaEstado = cache.estadoSemRota;
        }
    }

    String corrigirCidade(String cidade) {
        if ("Sao Paulo".equals(cidade)) return "São Paulo";
        if ("Brasilia".equals(cidade)) return "Brasília";
        if ("Goiania".equals(cidade)) return "Goiânia";
        if ("Belem".equals(cidade)) return "Belém";
        if ("Vitoria".equals(cidade)) return "Vitória";
        if ("Florianopolis".equals(cidade)) return "Florianópolis";
        if ("Cuiaba".equals(cidade)) return "Cuiabá";
        if ("Joao Pessoa".equals(cidade)) return "João Pessoa";
        if ("Sao Luis".equals(cidade)) return "São Luís";
        if ("Cape Town".equals(cidade)) return "Cidade do Cabo";
        if ("Lisbon".equals(cidade)) return "Lisboa";
        if ("Rosario".equals(cidade)) return "Rosário";
        if ("Juazeiro Do Norte".equals(cidade)) return "Juazeiro do Norte";
        return cidade;
    }

    String nomeAeroportoPortugues(Aeroporto ap) {
        if (ap.nome == null) return "";
        String bruto = ap.nome.trim().replaceAll("\\s+", " ");
        if (bruto.isEmpty() || bruto.equalsIgnoreCase(ap.iata)
                || bruto.equalsIgnoreCase(ap.icao))
            return "";

        String base = bruto;
        boolean internacional = false;
        String minusculo = base.toLowerCase(Locale.ROOT);
        String[] sufixosInternacionais = {
                " international airport", " intl. airport", " intl airport",
                " international", " intl.", " intl"
        };
        for (String sufixo : sufixosInternacionais) {
            if (minusculo.endsWith(sufixo)) {
                base = base.substring(0, base.length() - sufixo.length()).trim();
                internacional = true;
                minusculo = base.toLowerCase(Locale.ROOT);
                break;
            }
        }
        if (!internacional) {
            String[] sufixos = {" airport", " aerodrome", " airfield"};
            for (String sufixo : sufixos) {
                if (minusculo.endsWith(sufixo)) {
                    base = base.substring(0, base.length() - sufixo.length()).trim();
                    break;
                }
            }
        }

        // Traduz só os termos genéricos e nomes de cidade conhecidos;
        // o nome próprio do aeroporto continua sendo o que a fonte mandou.
        base = base.replace("Sao Paulo", "São Paulo")
                .replace("Brasilia", "Brasília")
                .replace("Goiania", "Goiânia")
                .replace("Belem", "Belém")
                .replace("Vitoria", "Vitória")
                .replace("Florianopolis", "Florianópolis")
                .replace("Cuiaba", "Cuiabá")
                .replace("Joao Pessoa", "João Pessoa")
                .replace("Sao Luis", "São Luís")
                .replace("Cape Town", "Cidade do Cabo")
                .replace("Lisbon", "Lisboa")
                .replace("Rosario", "Rosário")
                .replace("London", "Londres").replace("Tokyo", "Tóquio")
                .replace("Madrid", "Madri").replace("Paris", "Paris")
                .replace("Governor", "Governador")
                .replace("Deputy", "Deputado")
                .replace("International", "Internacional")
                .replace("Airport", "Aeroporto")
                .trim();
        while (base.endsWith("-") || base.endsWith("–") || base.endsWith(","))
            base = base.substring(0, base.length() - 1).trim();
        if (base.isEmpty() || base.equalsIgnoreCase(ap.iata)
                || base.equalsIgnoreCase(ap.icao))
            return "";

        // Se a fonte só repetiu a cidade, isso não identifica o aeroporto
        // (ex.: "São Paulo" não diz se é Guarulhos ou Congonhas).
        String cidade = corrigirCidade(ap.cidade == null ? "" : ap.cidade.trim());
        if (!cidade.isEmpty() && base.equalsIgnoreCase(cidade)) return "";

        if (base.toLowerCase(Locale.ROOT).startsWith("aeroporto")) return base;
        return "Aeroporto " + (internacional ? "Internacional " : "") + "de " + base;
    }

    String nomeCurtoAeroporto(Aeroporto ap) {
        String aeroporto = nomeAeroportoPortugues(ap);
        String nome = !ap.cidade.isEmpty() ? corrigirCidade(ap.cidade) : aeroporto;
        String codigo = !ap.iata.isEmpty() ? ap.iata : ap.icao;
        if (nome.isEmpty()) nome = codigo;
        String pais = paisPortugues(ap);
        if (!pais.isEmpty() && !nome.toLowerCase(Locale.ROOT)
                .contains(pais.toLowerCase(Locale.ROOT))) {
            nome = nome + ", " + pais;
        }
        if (!aeroporto.isEmpty() && !nome.equals(aeroporto)
                && !nome.toLowerCase(Locale.ROOT)
                        .contains(aeroporto.toLowerCase(Locale.ROOT))) {
            nome = nome + " — " + aeroporto;
        }
        if (!codigo.isEmpty() && !nome.equals(codigo)) return nome + " (" + codigo + ")";
        return nome;
    }

    static volatile Map<String, String> isoPorNomeCache = null;
    String isoPorNomePt(String nome) {
        String mapaIso = "Brasil=BR,Argentina=AR,África do Sul=ZA,Estados Unidos=US,Reino Unido=GB,França=FR,Espanha=ES,Portugal=PT,Itália=IT,Alemanha=DE,Países Baixos=NL,Bélgica=BE,Suíça=CH,Áustria=AT,Dinamarca=DK,Noruega=NO,Suécia=SE,Finlândia=FI,Irlanda=IE,Polônia=PL,Tchéquia=CZ,Hungria=HU,Romênia=RO,Bulgária=BG,Grécia=GR,Turquia=TR,Rússia=RU,Ucrânia=UA,Emirados Árabes Unidos=AE,Catar=QA,Arábia Saudita=SA,Israel=IL,Egito=EG,Marrocos=MA,Argélia=DZ,Tunísia=TN,Líbia=LY,Angola=AO,Moçambique=MZ,Namíbia=NA,Botsuana=BW,Zâmbia=ZM,Tanzânia=TZ,Quênia=KE,Etiópia=ET,Nigéria=NG,Gana=GH,Senegal=SN,Chile=CL,Peru=PE,Colômbia=CO,Equador=EC,Bolívia=BO,Paraguai=PY,Uruguai=UY,Venezuela=VE,Guiana=GY,Suriname=SR,Guiana Francesa=GF,Panamá=PA,Costa Rica=CR,México=MX,Cuba=CU,República Dominicana=DO,Haiti=HT,Jamaica=JM,Bahamas=BS,Canadá=CA,Japão=JP,Coreia do Sul=KR,China=CN,Hong Kong=HK,Taiwan=TW,Tailândia=TH,Vietnã=VN,Malásia=MY,Singapura=SG,Indonésia=ID,Filipinas=PH,Índia=IN,Paquistão=PK,Sri Lanka=LK,Bangladesh=BD,Nepal=NP,Austrália=AU,Nova Zelândia=NZ,Guatemala=GT,Honduras=HN,Nicarágua=NI,El Salvador=SV,Costa do Marfim=CI,RD Congo=CD";
        if (isoPorNomeCache == null) {
            // Sincronizado: tela e fundo inicializando o mesmo
            // HashMap em paralelo corrompia o cache (P1-6).
            synchronized (MainActivity.class) {
                if (isoPorNomeCache == null) {
                    Map<String, String> m = new HashMap<>();
                    for (String par : mapaIso.split(",")) {
                        int i = par.lastIndexOf('=');
                        m.put(par.substring(0, i), par.substring(i + 1));
                    }
                    isoPorNomeCache = Collections.unmodifiableMap(m);
                }
            }
        }
        String iso = isoPorNomeCache.get(nome);
        return iso == null ? "" : iso;
    }
    static final ConcurrentHashMap<String, String> cachePaisIdioma = new ConcurrentHashMap<>();
    String paisIdioma(Aeroporto ap) {
        String iso = ap.paisIso;
        if (iso.length() != 2) iso = isoPorNomePt(paisPortugues(ap));
        if (iso.length() == 2) {
            String chaveCache = iso + "|" + idioma;
            String nome = cachePaisIdioma.get(chaveCache);
            if (nome == null) {
                nome = new Locale.Builder().setRegion(iso).build().getDisplayCountry(localeIdioma()).trim();
                if (!nome.isEmpty() && !nome.equalsIgnoreCase(iso))
                    cachePaisIdioma.put(chaveCache, nome);
                else nome = "";
            }
            if (!nome.isEmpty()) return nome;
        }
        if (idioma == 1 && !ap.pais.isEmpty() && ap.pais.length() > 2) return ap.pais;
        return paisPortugues(ap);
    }
    String paisOrigemIdioma(String pais) {
        if (pais == null || pais.isEmpty()) return "";
        Aeroporto ap = new Aeroporto(); ap.pais = pais;
        if (pais.length() == 2) ap.paisIso = pais.toUpperCase(Locale.ROOT);
        String nome = paisIdioma(ap);
        return nome.isEmpty() ? pais : nome;
    }
    // Tabela de capitais repartida uma vez só (antes: split de 83
    // capitais + Normalizer por aeroporto, por cartão, por atualização).
    static volatile Map<String, String[]> capitaisPorNome = null;
    static Map<String, String[]> capitaisPorNome() {
        if (capitaisPorNome == null) {
            synchronized (MainActivity.class) {
                if (capitaisPorNome == null) {
                    Map<String, String[]> m = new HashMap<>();
                    for (String item : CAPITAIS.split(";")) {
                        String[] f = item.split("\\|");
                        if (f.length != 6) continue;
                        for (int i = 3; i < 6; i++) m.put(semAcento(f[i]), f);
                    }
                    capitaisPorNome = Collections.unmodifiableMap(m);
                }
            }
        }
        return capitaisPorNome;
    }
    String cidadeIdioma(String cidade) {
        String c = corrigirCidade(cidade == null ? "" : cidade.trim());
        // Capital conhecida em qualquer lingua sai na lingua da tela
        // (London/Londres, Tokyo/Toquio/Madrid/Madri sem misturar).
        String[] cap = capitaisPorNome().get(semAcento(c));
        if (cap != null) return cap[3 + idioma];
        if (idioma == 1) {
            switch (c) {
                case "Lisboa": return "Lisbon";
                case "Cidade do Cabo": return "Cape Town";
                case "Rosário": return "Rosario";
                case "São Paulo": return "Sao Paulo";
                case "Brasília": return "Brasilia";
                default: return c;
            }
        }
        if (idioma == 2) {
            switch (c) {
                case "Cidade do Cabo": return "Ciudad del Cabo";
                case "São Paulo": return "San Pablo";
                default: return c;
            }
        }
        return c;
    }
    String nomeAeroportoIdioma(Aeroporto ap) {
        if (idioma == 0) return nomeAeroportoPortugues(ap);
        String bruto = ap.nome == null ? "" : ap.nome.trim().replaceAll("\\s+", " ");
        if (bruto.isEmpty() || bruto.equalsIgnoreCase(ap.iata) || bruto.equalsIgnoreCase(ap.icao)) return "";
        if (idioma == 1) {
            String b = bruto.replace("São Paulo", "Sao Paulo").replace("Brasília", "Brasilia")
                    .replace("Governador", "Governor").replace("Internacional", "International")
                    .replace("Aeroporto", "Airport").replace("Londres", "London")
                    .replace("Tóquio", "Tokyo").replace("Madri", "Madrid");
            String min = b.toLowerCase(Locale.ROOT);
            if (min.contains("airport") || min.contains("aerodrome") || min.contains("airfield")) return b;
            return b + " Airport";
        }
        // espanhol: traduz o termo genérico, mantém o nome próprio da fonte
        String base = bruto;
        boolean internacional = false;
        String min = base.toLowerCase(Locale.ROOT);
        for (String suf : new String[]{" international airport"," intl. airport"," intl airport"," international"," intl."," intl"," airport"," aerodrome"," airfield"}) {
            if (min.endsWith(suf)) {
                internacional = suf.contains("international") || suf.contains("intl");
                base = base.substring(0, base.length() - suf.length()).trim();
                break;
            }
        }
        base = base.replace("Sao Paulo", "San Pablo").replace("São Paulo", "San Pablo")
                .replace("Lisbon", "Lisboa").replace("London", "Londres")
                .replace("Tokyo", "Tokio").replace("Tóquio", "Tokio")
                .replace("Cape Town", "Ciudad del Cabo").trim();
        if (base.isEmpty()) return "";
        if (base.toLowerCase(Locale.ROOT).startsWith("aeropuerto")) return base;
        return "Aeropuerto " + (internacional ? "Internacional " : "") + "de " + base;
    }
    String nomeCurtoAeroportoIdioma(Aeroporto ap) {
        String aeroporto = nomeAeroportoIdioma(ap);
        String nome = !ap.cidade.isEmpty() ? cidadeIdioma(ap.cidade) : aeroporto;
        String codigo = !ap.iata.isEmpty() ? ap.iata : ap.icao;
        if (nome.isEmpty()) nome = codigo;
        String pais = paisIdioma(ap);
        if (!pais.isEmpty() && !nome.toLowerCase(Locale.ROOT).contains(pais.toLowerCase(Locale.ROOT)))
            nome = nome + ", " + pais;
        if (!aeroporto.isEmpty() && !nome.equals(aeroporto)
                && !nome.toLowerCase(Locale.ROOT).contains(aeroporto.toLowerCase(Locale.ROOT)))
            nome = nome + " — " + aeroporto;
        if (!codigo.isEmpty() && !nome.equals(codigo)) return nome + " (" + codigo + ")";
        return nome;
    }
    // Rota montada na hora, no idioma atual (nada de texto guardado em português).
    String textoRotaAviao(Aviao a) {
        if (a.rotaAeroportos == null || a.rotaAeroportos.size() < 2) return "";
        int n = a.rotaAeroportos.size();
        StringBuilder sb = new StringBuilder();
        sb.append(tr("Saiu de ","From ","Salió de ")).append(nomeCurtoAeroportoIdioma(a.rotaAeroportos.get(0)));
        for (int i = 1; i + 1 < n; i++)
            sb.append(tr(", passa em ",", via ",", pasa por ")).append(nomeCurtoAeroportoIdioma(a.rotaAeroportos.get(i)));
        sb.append(tr(" — indo pra "," — going to "," — va a ")).append(nomeCurtoAeroportoIdioma(a.rotaAeroportos.get(n - 1)));
        return sb.toString();
    }
    String detalheRotaAviao(Aviao a) {
        if (a.rotaAeroportos == null || a.rotaAeroportos.size() < 2) return "";
        int n = a.rotaAeroportos.size();
        StringBuilder sb = new StringBuilder();
        sb.append("\n🧭 ").append(tr("Saiu de ","From ","Salió de ")).append(nomeCurtoAeroportoIdioma(a.rotaAeroportos.get(0)));
        for (int i = 1; i + 1 < n; i++)
            sb.append("\n🛬 ").append(tr("Passa em ","Via ","Pasa por ")).append(nomeCurtoAeroportoIdioma(a.rotaAeroportos.get(i)));
        sb.append("\n🏁 ").append(tr("Indo pra ","Going to ","Va a ")).append(nomeCurtoAeroportoIdioma(a.rotaAeroportos.get(n - 1)));
        String horaOrigem = horaLocalAeroporto(a.rotaAeroportos.get(0));
        String horaDestino = horaLocalAeroporto(a.rotaAeroportos.get(n - 1));
        if (!horaOrigem.isEmpty() || !horaDestino.isEmpty()) {
            sb.append("\n🕐 ").append(tr("Que horas são agora lá: ","What time it is there now: ","Qué hora es ahora allí: "));
            if (!horaOrigem.isEmpty()) sb.append(tr("origem ","origin ","origen ")).append(horaOrigem);
            if (!horaOrigem.isEmpty() && !horaDestino.isEmpty()) sb.append(" • ");
            if (!horaDestino.isEmpty()) sb.append(tr("destino ","destination ","destino ")).append(horaDestino);
        }
        sb.append(tr("\n(Rota provável pelo número do voo.)","\n(Probable route by flight number.)","\n(Ruta probable por número de vuelo.)"));
        return sb.toString();
    }

    String textoRota(CandidatoRota candidato) {
        // Frase curta e clara: de onde saiu e pra onde vai
        int n = candidato.aeroportos.size();
        StringBuilder s = new StringBuilder();
        s.append("Saiu de ").append(nomeCurtoAeroporto(candidato.aeroportos.get(0)));
        for (int i = 1; i + 1 < n; i++)
            s.append(", passa em ").append(nomeCurtoAeroporto(candidato.aeroportos.get(i)));
        s.append(" — indo pra ").append(nomeCurtoAeroporto(candidato.aeroportos.get(n - 1)));
        return s.toString();
    }

    String detalheRota(CandidatoRota candidato) {
        // Uma vez só, em linhas separadas: saiu / passa / indo pra
        int n = candidato.aeroportos.size();
        StringBuilder s = new StringBuilder();
        s.append("\n🧭 Saiu de ").append(nomeCurtoAeroporto(candidato.aeroportos.get(0)));
        for (int i = 1; i + 1 < n; i++)
            s.append("\n🛬 Passa em ").append(nomeCurtoAeroporto(candidato.aeroportos.get(i)));
        s.append("\n🏁 Indo pra ").append(nomeCurtoAeroporto(candidato.aeroportos.get(n - 1)));
        s.append("\n(Rota provável pelo número do voo.)");
        return s.toString();
    }
    static double distanciaKm(double la1, double lo1, double la2, double lo2) {
        double dLa = Math.toRadians(la2 - la1), dLo = Math.toRadians(lo2 - lo1);
        double h = Math.sin(dLa / 2) * Math.sin(dLa / 2)
                + Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2))
                * Math.sin(dLo / 2) * Math.sin(dLo / 2);
        h = Math.max(0, Math.min(1, h)); // antipoda: h>1 virava NaN
        return 6371.0 * 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h));
    }
    static double rumoGraus(double la1, double lo1, double la2, double lo2) {
        double dLo = Math.toRadians(lo2 - lo1);
        double y = Math.sin(dLo) * Math.cos(Math.toRadians(la2));
        double x = Math.cos(Math.toRadians(la1)) * Math.sin(Math.toRadians(la2))
                - Math.sin(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.cos(dLo);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }
    String cardeal(double g) {
        String[] n = idioma == 1
            ? new String[]{"North","Northeast","East","Southeast","South","Southwest","West","Northwest"}
            : idioma == 2
            ? new String[]{"Norte","Noreste","Este","Sureste","Sur","Suroeste","Oeste","Noroeste"}
            : new String[]{"Norte","Nordeste","Leste","Sudeste","Sul","Sudoeste","Oeste","Noroeste"};
        if (!Double.isFinite(g)) return n[0];
        double norm = ((g % 360) + 360) % 360;
        return n[(int) Math.round(norm / 45.0) % 8];
    }
    // Sigla da bussola (2.30), 8 posicoes, troca com a lingua.
    String siglaCardeal(double g) {
        String[] n = idioma == 1
            ? new String[]{"N","NE","E","SE","S","SW","W","NW"}
            : idioma == 2
            ? new String[]{"N","NE","E","SE","S","SO","O","NO"}
            : new String[]{"N","NE","L","SE","S","SO","O","NO"};
        if (!Double.isFinite(g)) return n[0];
        double norm = ((g % 360) + 360) % 360;
        return n[(int) Math.round(norm / 45.0) % 8];
    }
    String fmt(double v, int casas) {
        // Sem String.format/NumberFormat por número: cartão chama isto
        // várias vezes, 36 cartões por atualização.
        if (!Double.isFinite(v)) return "—";
        if (casas <= 0) return Long.toString(Math.round(v));
        long mult = 1;
        for (int i = 0; i < casas; i++) mult *= 10;
        long arred = Math.round(v * mult);
        String sinal = arred < 0 ? "-" : "";
        long abs = Math.abs(arred);
        String frac = Long.toString(abs % mult);
        while (frac.length() < casas) frac = "0" + frac;
        return sinal + (abs / mult) + (idioma == 1 ? "." : ",") + frac;
    }

    String companhia(String voo) {
        if (voo == null || voo.length() < 3) return "";
        String vUp = voo.toUpperCase(Locale.ROOT);
        if (vUp.startsWith("GUARA")) return tr("Esquadrão Guará (FAB)","Guara Squadron (Brazilian Air Force)","Escuadrón Guará (FAB)");
        if (vUp.startsWith("PIONE")) return tr("Esquadrão Pioneiro (FAB)","Pioneiro Squadron (Brazilian Air Force)","Escuadrón Pioneiro (FAB)");
        if (vUp.startsWith("NAVY")) return tr("Marinha dos EUA","US Navy","Marina de EE. UU.");
        if (vUp.startsWith("ARMY")) return tr("Exército dos EUA","US Army","Ejército de EE. UU.");
        String c = voo.substring(0, 3).toUpperCase(Locale.ROOT);
        switch (c) {
            case "GLO": return "Gol";
            case "AZU": return "Azul";
            case "TAM": case "LAN": return "LATAM";
            case "THY": return "Turkish Airlines";
            case "AAL": return "American Airlines";
            case "UAL": return "United";
            case "DAL": return "Delta";
            case "AFR": return "Air France";
            case "DLH": return "Lufthansa";
            case "KLM": return "KLM";
            case "IBE": return "Iberia";
            case "TAP": return "TAP";
            case "UAE": return "Emirates";
            case "QTR": return "Qatar Airways";
            case "AVA": return "Avianca";
            case "ARG": return "Aerolíneas Argentinas";
            case "CMP": return "Copa Airlines";
            case "AMX": return "Aeroméxico";
            case "ACA": return "Air Canada";
            case "BAW": return "British Airways";
            case "SWR": return "Swiss";
            case "ETD": return "Etihad";
            case "ETH": return "Ethiopian Airlines";
            case "FDX": return "FedEx (carga)";
            case "UPS": return "UPS (carga)";
            case "GTI": return "Atlas Air (carga)";
            case "CLX": return "Cargolux (carga)";
            case "ABX": return "ABX Air (carga)";
            case "FAB": case "BRS": return tr("Força Aérea Brasileira","Brazilian Air Force","Fuerza Aérea Brasileña");
            case "RCH": return tr("Transporte da Força Aérea dos EUA","US Air Force transport","Transporte de la Fuerza Aérea de EE. UU.");
            default: return "";
        }
    }
    String modelo(String tipo) {
        if (tipo == null) return "";
        switch (tipo.toUpperCase(Locale.ROOT)) {
            case "B38M": return "Boeing 737 MAX 8";
            case "B37M": return "Boeing 737 MAX 7";
            case "B741": case "B742": case "B743": case "B744": return "Boeing 747";
            case "B748": return "Boeing 747-8";
            case "A388": return "Airbus A380";
            case "A343": case "A346": return "Airbus A340";
            case "B77L": return "Boeing 777-200LR";
            case "B772": return "Boeing 777-200";
            case "B773": return "Boeing 777-300";
            case "A35K": return "Airbus A350-1000";
            case "DH8D": return "De Havilland Dash 8 Q400 (hélice)";
            case "SR22": return "Cirrus SR22 (avião pequeno)";
            case "SR20": return "Cirrus SR20 (avião pequeno)";
            case "A109": return "AgustaWestland AW109 (helicóptero)";
            case "B429": return "Bell 429 (helicóptero)";
            case "B407": return "Bell 407 (helicóptero)";
            case "EC45": return "Airbus H145 (helicóptero)";
            case "AS65": return "Airbus H155 (helicóptero)";
            case "B39M": return "Boeing 737 MAX 9";
            case "B738": return "Boeing 737-800";
            case "B737": return "Boeing 737";
            case "B763": return "Boeing 767-300";
            case "B77W": return "Boeing 777-300ER";
            case "B788": return "Boeing 787-8 Dreamliner";
            case "B789": return "Boeing 787-9 Dreamliner";
            case "A319": return "Airbus A319";
            case "A320": return "Airbus A320";
            case "A20N": return "Airbus A320neo";
            case "A321": return "Airbus A321";
            case "A21N": return "Airbus A321neo";
            case "A332": return "Airbus A330-200";
            case "A333": return "Airbus A330-300";
            case "A339": return "Airbus A330-900neo";
            case "A359": return "Airbus A350-900";
            case "E190": return "Embraer E190";
            case "E195": return "Embraer E195";
            case "E290": return "Embraer E190-E2";
            case "E295": return "Embraer E195-E2";
            case "AT45": return "ATR 42 (hélice)";
            case "AT76": return "ATR 72 (hélice)";
            case "E50P": return "Embraer Phenom 100 (jatinho particular)";
            case "E55P": return "Embraer Phenom 300 (jatinho particular)";
            case "E35L": return "Embraer Legacy (jatinho particular)";
            case "GL5T": case "GLEX": return "Bombardier Global (jatinho particular)";
            case "C152": return "Cessna 152 (escola)";
            case "C172": return "Cessna 172 (escola)";
            case "C182": return "Cessna 182";
            case "C208": return "Cessna Caravan (hélice)";
            case "PA28": return "Piper Cherokee (escola)";
            case "BE20": return "Beechcraft King Air (hélice)";
            case "PC12": return "Pilatus PC-12 (hélice)";
            case "AT5T": case "AT8T": return "Air Tractor (agrícola)";
            case "H125": case "AS50": return "Airbus H125 (helicóptero)";
            case "H130": case "EC30": return "Airbus H130 (helicóptero)";
            case "EC35": return "Airbus H135 (helicóptero)";
            case "B06": return "Bell 206 (helicóptero)";
            case "R44": return "Robinson R44 (helicóptero)";
            case "R66": return "Robinson R66 (helicóptero)";
            case "S76": return "Sikorsky S-76 (helicóptero)";
            case "E314": case "TUCA": return tr("Super Tucano (instrução militar)","Super Tucano (military trainer)","Super Tucano (instrucción militar)");
            case "C390": case "KC39": return tr("KC-390 (cargueiro militar)","KC-390 (military cargo)","KC-390 (carguero militar)");
            case "C97": return tr("C-97 Brasília (transporte militar)","C-97 Brasilia (military transport)","C-97 Brasilia (transporte militar)");
            case "E99": return tr("E-99 (radar aéreo militar)","E-99 (military airborne radar)","E-99 (radar aéreo militar)");
            case "P3": case "P3OR": return tr("P-3 (patrulha marítima)","P-3 (maritime patrol)","P-3 (patrulla marítima)");
            case "C17": return tr("C-17 (cargueiro militar)","C-17 (military cargo)","C-17 (carguero militar)");
            case "C130": case "C30J": return tr("C-130 Hércules (transporte militar)","C-130 Hercules (military transport)","C-130 Hércules (transporte militar)");
            default: return "";
        }
    }
    String companhiaTraduzida(String voo) {
        return companhia(voo).replace("(carga)", tr("(carga)","(cargo)","(carga)"));
    }
    String modeloTraduzido(String tipo) {
        return modelo(tipo)
                .replace("(hélice)", tr("(hélice)","(propeller)","(hélice)"))
                .replace("(jatinho particular)", tr("(jatinho particular)","(private jet)","(jet privado)"))
                .replace("(escola)", tr("(escola)","(trainer)","(escuela)"))
                .replace("(agrícola)", tr("(agrícola)","(crop duster)","(agrícola)"))
                .replace("(helicóptero)", tr("(helicóptero)","(helicopter)","(helicóptero)"))
                .replace("(avião pequeno)", tr("(avião pequeno)","(small plane)","(avión pequeño)"));
    }
    String traducaoCodigos(Aviao a) {
        StringBuilder t = new StringBuilder();
        String comp = companhiaTraduzida(a.voo);
        String reg = a.registro == null ? "" : a.registro.toUpperCase(Locale.ROOT);
        if (!comp.isEmpty()) {
            String pref = a.voo.toUpperCase(Locale.ROOT);
            int tamPref = pref.startsWith("GUARA") || pref.startsWith("PIONE") ? 5
                    : pref.startsWith("NAVY") || pref.startsWith("ARMY") ? 4 : 3;
            t.append("🏢 ").append(pref.substring(0, Math.min(tamPref, pref.length())))
             .append(" = ").append(comp);
        } else if (reg.startsWith("PT-") || reg.startsWith("PR-") || reg.startsWith("PS-")
                || reg.startsWith("PP-") || reg.startsWith("PU-")) {
            t.append("🏷️ ").append(reg).append(tr(" = matrícula brasileira (a placa do avião)"," = Brazilian registration (the plane plate)"," = matrícula brasileña (la placa del avión)"));
        } else if (reg.startsWith("N") && reg.length() > 2) {
            t.append("🏷️ ").append(reg).append(tr(" = matrícula americana (a placa do avião)"," = US registration (the plane plate)"," = matrícula estadounidense (la placa del avión)"));
        }
        String mod = modeloTraduzido(a.tipo);
        if (!mod.isEmpty()) {
            if (t.length() > 0) t.append("\n");
            t.append("🛩️ ").append(a.tipo.toUpperCase(Locale.ROOT)).append(" = ").append(mod);
        }
        return t.toString();
    }
    String linhaAviao(Aviao a) {
        if (temPosicao) {
            double[] agora = a.latLonAgora();
            a.distKm = distanciaKm(centroLat, centroLon, agora[0], agora[1]);
            a.rumoDeMim = rumoGraus(centroLat, centroLon, agora[0], agora[1]);
        }
        StringBuilder s = new StringBuilder();
        s.append(a.militar ? "\u2605 " : "\u2708\uFE0F ").append(nomeVoo(a));
        if (a.militar) s.append(tr("  •  militar","  •  military","  •  militar"));
        if (!a.registro.isEmpty() && !a.registro.equals(a.voo)) s.append("  •  ").append(a.registro);
        if (!a.tipo.isEmpty()) s.append("  •  ").append(a.tipo);
        if (!a.paisOrigem.isEmpty()) s.append("  •  ").append(paisOrigemIdioma(a.paisOrigem));
        String tradLista = traducaoCodigos(a);
        if (!tradLista.isEmpty()) s.append("\n").append(tradLista);
        s.append("\n📍 ").append(tr("Está a ","It is ","Está a ")).append(fmt(a.distKm, a.distKm < 10 ? 1 : 0))
         .append(centroEhLugar
                 ? tr(" km do centro buscado, pro lado "," km from the searched center, to the "," km del centro buscado, hacia el ")
                 : tr(" km daqui, pro lado "," km from here, to the "," km de aquí, hacia el "))
         .append(cardeal(a.rumoDeMim));
        if (a.solo) s.append(tr("  •  no solo","  •  on ground","  •  en tierra"));
        else if (a.altM >= 0) s.append(tr("  •  altura ","  •  altitude ","  •  altura ")).append(fmt(a.altM, 0)).append(" m (")
                .append(fmt(a.altM / 0.3048, 0)).append(tr(" pés)"," ft)"," pies)"));
        if (a.velKmh >= 0) s.append("  •  ").append(fmt(a.velKmh, 0)).append(" km/h");
        String vertLista = textoVertical(a);
        if (!vertLista.isEmpty()) s.append("  •  ").append(vertLista);
        if (a.rotaEstado == ROTA_ACHADA && !textoRotaAviao(a).isEmpty()) {
            s.append("\n🧭 ").append(textoRotaAviao(a));
        } else if (a.rotaEstado == ROTA_PROCURANDO) {
            s.append("\n🧭 ").append(tr("Procurando de onde saiu e pra onde vai…","Looking up where from / where to…","Buscando de dónde y a dónde…"));
        } else if (a.rotaEstado == ROTA_NAO_ACHADA) {
            s.append("\n🧭 ").append(tr("Não achei de onde saiu nem pra onde vai","Route not found","No encontré la ruta"));
        } else if (a.rotaEstado == ROTA_ERRO) {
            s.append("\n🧭 ").append(tr("Não consegui procurar a rota agora","Could not look up route now","No pude buscar la ruta ahora"));
        } else if (vooElegivelParaRota(a)) {
            // Rota automática: já está na fila, sem precisar tocar.
            s.append("\n🧭 ").append(tr("Procurando de onde saiu e pra onde vai…","Looking up where from / where to…","Buscando de dónde y a dónde…"));
        }
        return s.toString();
    }

    // Rota curta pro cartão: cidade/código, sem nome gigante de
    // aeroporto (nome completo fica no detalhe ao clicar).
    String rotaCurta(Aviao a) {
        if (a.rotaAeroportos == null || a.rotaAeroportos.size() < 2) return "";
        // Cartão mostra origem -> destino: com escala no meio a linha
        // estourava e o corte comia justamente o destino (2.19).
        // Rota completa, com escala, fica no detalhe ao clicar.
        java.util.List<Aeroporto> pontas = new ArrayList<>();
        pontas.add(a.rotaAeroportos.get(0));
        pontas.add(a.rotaAeroportos.get(a.rotaAeroportos.size() - 1));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pontas.size(); i++) {
            Aeroporto ap = pontas.get(i);
            if (i > 0) sb.append(" → ");
            String nome = !ap.cidade.isEmpty() ? cidadeIdioma(ap.cidade)
                    : !ap.iata.isEmpty() ? ap.iata : ap.icao;
            sb.append(nome);
            if (!ap.iata.isEmpty() && !nome.equals(ap.iata))
                sb.append(" (").append(ap.iata).append(")");
        }
        return sb.toString();
    }
    // Corta a linha do cartão pra caber numa linha visual só: linha
    // comprida quebrava em 2, estourava as 4 linhas fixas e a última
    // ficava cortada/sobreposta ao atualizar (vídeo 2.18).
    static String cortaLinha(String t, int max) {
        if (t == null) return "";
        if (t.length() <= max) return t;
        int fim = max - 1;
        // Nao parte emoji/par substituto no meio.
        if (fim > 0 && Character.isHighSurrogate(t.charAt(fim - 1))) fim--;
        return t.substring(0, fim).trim() + "…";
    }
    // Cartão leve, sempre 4 linhas: altura estável rolando (rota
    // chegando não faz o cartão crescer e pular debaixo do dedo).
    String linhaAviaoCurta(Aviao a) {
        if (temPosicao) {
            double[] agora = a.latLonAgora();
            a.distKm = distanciaKm(centroLat, centroLon, agora[0], agora[1]);
            a.rumoDeMim = rumoGraus(centroLat, centroLon, agora[0], agora[1]);
        }
        StringBuilder s = new StringBuilder();
        s.append(a.militar ? "\u2605 " : "\u2708\uFE0F ").append(nomeVoo(a));
        if (a.militar) s.append(tr("  •  militar","  •  military","  •  militar"));
        if (!a.registro.isEmpty() && !a.registro.equals(a.voo)) s.append("  •  ").append(a.registro);
        if (!a.tipo.isEmpty()) s.append("  •  ").append(a.tipo);
        // Cartao curto traduzido igual ao detalhe (antes vazava
        // "FedEx (carga)"/"ATR 72 (helice)" em EN/ES).
        String comp = companhiaTraduzida(a.voo);
        String mod = modeloTraduzido(a.tipo);
        s.append("\n");
        if (!comp.isEmpty()) s.append(comp);
        if (!comp.isEmpty() && !mod.isEmpty()) s.append("  •  ");
        if (!mod.isEmpty()) s.append(mod);
        if (comp.isEmpty() && mod.isEmpty())
            s.append(!a.paisOrigem.isEmpty() ? paisOrigemIdioma(a.paisOrigem)
                    : tr("toque pra detalhes","tap for details","toca para detalles"));
        s.append("\n📍 ").append(fmt(a.distKm, a.distKm < 10 ? 1 : 0)).append(" km ")
         .append(cardeal(a.rumoDeMim));
        if (a.solo) s.append(tr(" · no solo"," · on ground"," · en tierra"));
        else if (a.altM >= 0) s.append(" · ").append(fmt(a.altM, 0)).append(" m");
        if (a.velKmh >= 0) s.append(" · ").append(fmt(a.velKmh, 0)).append(" km/h");
        String vert = textoVerticalCurto(a);
        if (!vert.isEmpty()) s.append(" · ").append(vert);
        s.append("\n🧭 ");
        if (a.rotaEstado == ROTA_ACHADA && !rotaCurta(a).isEmpty()) s.append(rotaCurta(a));
        else if (a.rotaEstado == ROTA_NAO_ACHADA)
            s.append(tr("rota não achada — toque pra detalhes","route not found — tap for details","ruta no encontrada — toca para detalles"));
        else if (a.rotaEstado == ROTA_ERRO)
            s.append(tr("rota indisponível agora","route unavailable now","ruta no disponible ahora"));
        else if (vooElegivelParaRota(a))
            s.append(tr("procurando rota…","looking up route…","buscando ruta…"));
        else s.append(tr("sem rota na fonte pública","no route in public source","sin ruta en la fuente pública"));
        String[] linhas = s.toString().split("\n", -1);
        StringBuilder fim = new StringBuilder();
        float fonte = getResources().getConfiguration().fontScale;
        int maxChars = fonte > 1.2f ? 38 : fonte > 1.05f ? 45 : 52;
        for (int i = 0; i < linhas.length; i++) {
            if (i > 0) fim.append("\n");
            fim.append(cortaLinha(linhas[i], maxChars));
        }
        return fim.toString();
    }

    // Reaproveita os cartões que já estão na tela: atualizar só troca o
    // texto de quem mudou, sem reconstruir a lista inteira (era outra
    // causa da tremidinha a cada atualização).
    void desenharLista() {
        if (lista == null) return;
        if (avioes.isEmpty()) {
            for (TextView t : cartoesLista.values()) lista.removeView(t);
            cartoesLista.clear();
            if (cartaoVazio == null)
                cartaoVazio = texto("", 14, Color.parseColor("#94A3B8"), false);
            setTextoSeMudou(cartaoVazio, !temPosicao
                    ? tr("Toque em 📍 Minha posição para começar.","Tap 📍 My position to start.","Toca 📍 Mi posición para empezar.")
                    : !ultimoErro.isEmpty()
                        ? tr("Não consegui buscar agora. Vou tentar de novo sozinho.","Could not search now. I will retry on my own.","No pude buscar ahora. Reintentaré solo.")
                        : ultimaBuscaBoaEm == 0
                            ? tr("Buscando aviões…","Searching planes…","Buscando aviones…")
                            : raioKm != raioUltimaBoa
                                ? tr("Ainda não consegui buscar esse raio.","Still could not search this radius.","Aún no pude buscar este radio.")
                                : tr("Nenhum avião agora nesse raio. Tente um raio maior ou escolha uma cidade na busca.","No plane now in this radius. Try a larger radius or pick a city in search.","Ningún avión ahora en este radio. Prueba un radio mayor o elige una ciudad."));
            if (cartaoVazio.getParent() == null) lista.addView(cartaoVazio);
            if (btnMostrarMaisLista != null) btnMostrarMaisLista.setVisibility(View.GONE);
            return;
        }
        if (cartaoVazio != null && cartaoVazio.getParent() != null)
            lista.removeView(cartaoVazio);
        int naJanela = Math.min(limiteCartoes, avioes.size());
        java.util.Set<String> vivas = new java.util.HashSet<>();
        for (int i = 0; i < naJanela; i++) vivas.add(avioes.get(i).chave());
        // Janela sem chave repetida (mesmo cartao 2x derrubava a lista).
        java.util.List<Aviao> janela = new ArrayList<>();
        java.util.Set<String> vistas = new java.util.HashSet<>();
        for (int i = 0; i < naJanela; i++)
            if (vistas.add(avioes.get(i).chave())) janela.add(avioes.get(i));
        naJanela = janela.size();
        java.util.Iterator<Map.Entry<String, TextView>> it =
                cartoesLista.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, TextView> e = it.next();
            if (!vivas.contains(e.getKey())) {
                lista.removeView(e.getValue());
                it.remove();
            }
        }
        for (int i = 0; i < naJanela; i++) {
            Aviao a = janela.get(i);
            TextView t = cartoesLista.get(a.chave());
            if (t == null) {
                t = texto("", 14, Color.parseColor("#E2E8F0"), false);
                t.setPadding(dp(10), dp(8), dp(10), dp(8));
                // Minimo 4 linhas, mas fonte grande pode quebrar pra
                // mais: teto fixo de 4 cortava a rota em fonte 1.3
                // (34/34 cartoes). Altura cresce com a fonte, nao corta.
                t.setMinLines(4);
                t.setMaxLines(10);
                t.setIncludeFontPadding(true);
                t.setLineSpacing(dp(2), 1.05f);
                t.setMinHeight(dp(104)); // mínimo com respiro, sem sobrepor
                t.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                p.setMargins(0, dp(4), 0, dp(4));
                t.setLayoutParams(p);
                cartoesLista.put(a.chave(), t);
            }
            final Aviao alvo = a;
            t.setOnClickListener(cliqueSeguro(v -> selecionar(alvo, v)));
            setTextoSeMudou(t, linhaAviaoCurta(a));
            int corFundo = a == selecionado
                    ? Color.parseColor("#1E3A5F") : Color.parseColor("#0F2242");
            int corTexto = a == selecionado
                    ? Color.WHITE : Color.parseColor("#E2E8F0");
            if (!Integer.valueOf(corFundo).equals(t.getTag())) {
                t.setBackgroundColor(corFundo);
                t.setTextColor(corTexto);
                t.setTag(corFundo);
            }
        }
        // Reordena em lote só se a ordem mudou de verdade: remove/add
        // cartão por cartão disparava layout atrás de layout.
        boolean ordemCerta = lista.getChildCount() == naJanela;
        if (ordemCerta) for (int i = 0; i < naJanela; i++)
            if (lista.getChildAt(i) != cartoesLista.get(janela.get(i).chave())) {
                ordemCerta = false; break;
            }
        if (!ordemCerta) {
            lista.removeAllViews();
            for (int i = 0; i < naJanela; i++)
                lista.addView(cartoesLista.get(janela.get(i).chave()));
        }
        if (btnMostrarMaisLista != null) {
            int restantes = avioes.size() - naJanela;
            btnMostrarMaisLista.setVisibility(restantes > 0 ? View.VISIBLE : View.GONE);
            if (restantes > 0) btnMostrarMaisLista.setText(
                tr("⬇ Mostrar mais aviões (" + restantes + " restantes)",
                   "⬇ Show more planes (" + restantes + " left)",
                   "⬇ Mostrar más aviones (" + restantes + " restantes)"));
        }
    }

    void atualizarTextosLista() {
        // Só cartão visível troca texto: trocar texto de cartão fora da
        // tela remontava o layout da página inteira e engasgava a
        // rolagem. Fora da vista atualiza quando voltar (tique 1 s).
        int naJanela = Math.min(limiteCartoes, avioes.size());
        for (int i = 0; i < naJanela; i++) {
            Aviao a = avioes.get(i);
            TextView t = cartoesLista.get(a.chave());
            if (t != null && naTela(t)) setTextoSeMudou(t, linhaAviaoCurta(a));
        }
    }


    // Vertical curto só pro cartão caber numa linha; detalhe usa o
    // texto completo (subindo/descendo/nivelado).
    boolean pareceSolo(Aviao a) {
        return a.solo || (a.altM >= 0 && a.altM <= 30 && a.velKmh >= 0 && a.velKmh <= 80);
    }
    String textoVerticalCurto(Aviao a) {
        if (pareceSolo(a) || Double.isNaN(a.taxaVerticalFtMin)) return "";
        if (a.taxaVerticalFtMin > 300) return tr("↑ sobe","↑ climbs","↑ sube");
        if (a.taxaVerticalFtMin < -300) return tr("↓ desce","↓ descends","↓ baja");
        return tr("→ nível","→ level","→ nivel");
    }
    String textoVertical(Aviao a) {
        if (pareceSolo(a) || Double.isNaN(a.taxaVerticalFtMin)) return "";
        if (a.taxaVerticalFtMin > 300) return tr("↑ subindo","↑ climbing","↑ subiendo");
        if (a.taxaVerticalFtMin < -300) return tr("↓ descendo","↓ descending","↓ bajando");
        return tr("→ nivelado","→ level","→ nivelado");
    }
    String textoSquawk(Aviao a) {
        if (a.squawk == null) return "";
        switch (a.squawk) {
            case "7700": return tr("⚠️ Código 7700: emergência geral","⚠️ Code 7700: general emergency","⚠️ Código 7700: emergencia general");
            case "7600": return tr("⚠️ Código 7600: falha de rádio","⚠️ Code 7600: radio failure","⚠️ Código 7600: fallo de radio");
            case "7500": return tr("⚠️ Código 7500: interferência ilícita","⚠️ Code 7500: unlawful interference","⚠️ Código 7500: interferencia ilícita");
            default: return "";
        }
    }
    String paisIsoIdioma(String iso) {
        if (iso == null || iso.length() != 2) return "";
        String n = new Locale("", iso).getDisplayCountry(localeIdioma());
        return nomeLegivel(n) ? n : iso;
    }
    // Identidade ADSBdb só ao clicar (72% acha completo no teste Linux).
    void prepararIdentidade(Aviao a) {
        if (a == null || exemplo || a.id == null || a.id.isEmpty()) return;
        final String hex = a.id.toLowerCase(Locale.ROOT);
        long agora = System.currentTimeMillis();
        String[] cache = cacheIdentidade.get(hex);
        Long expira = cacheIdentidadeExpira.get(hex);
        if (cache != null && expira != null && agora < expira) { aplicarIdentidade(a, cache); return; }
        if (!identidadeEmConsulta.add(hex)) { a.identidadeEstado = 1; return; }
        a.identidadeEstado = 1;
        if (!executarSeguro(prioridadeExec, () -> {
            String[] resultado = null;
            try {
                RespostaHttp resp = baixarResposta("https://api.adsbdb.com/v0/aircraft/" + hex, 6000);
                if (resp.codigo == 200) {
                    JSONObject ac = new JSONObject(resp.corpo).optJSONObject("response");
                    ac = ac == null ? null : ac.optJSONObject("aircraft");
                    if (ac != null) resultado = new String[]{
                        ac.optString("type",""), ac.optString("manufacturer",""),
                        ac.optString("registered_owner",""),
                        ac.optString("registered_owner_country_iso_name",""),
                        ac.optString("registration","")};
                }
            } catch (Throwable ignored) {
            } finally {
                identidadeEmConsulta.remove(hex); // finally sempre (P1-1)
            }
            final String[] fim = resultado;
            cacheIdentidade.put(hex, fim == null ? new String[0] : fim);
            cacheIdentidadeExpira.put(hex, System.currentTimeMillis() + (fim == null ? 20 : 720) * 60 * 1000L);
            limitarCache(cacheIdentidade, 400);
            limitarCache(cacheIdentidadeExpira, 400);
            postSeguro(() -> {
                if (destruido) return;
                for (Aviao atual : avioes)
                    if (hex.equalsIgnoreCase(atual.id)) aplicarIdentidade(atual, fim);
                if (selecionado != null && hex.equalsIgnoreCase(selecionado.id)) mostrarDetalhe();
            });
        })) { identidadeEmConsulta.remove(hex); a.identidadeEstado = 3; }
    }
    void aplicarIdentidade(Aviao a, String[] id) {
        if (id == null || id.length < 5) { a.identidadeEstado = 3; return; }
        a.idTipo = id[0]; a.idFabricante = id[1]; a.idDono = id[2];
        a.idPaisIso = id[3]; a.idRegistro = id[4];
        a.identidadeEstado = 2;
        if (a.registro.isEmpty()) a.registro = id[4];
    }
    String textoIdentidade(Aviao a) {
        if (a.identidadeEstado == 1)
            return "\nℹ️ " + tr("Procurando identidade do avião…","Looking up aircraft identity…","Buscando identidad del avión…");
        if (a.identidadeEstado != 2) return "";
        StringBuilder t = new StringBuilder("\nℹ️ ");
        if (!a.idFabricante.isEmpty()) t.append(a.idFabricante).append(" ");
        t.append(a.idTipo);
        if (!a.idDono.isEmpty()) t.append(tr(" • dono/operador: "," • owner/operator: "," • dueño/operador: ")).append(a.idDono);
        String pais = paisIsoIdioma(a.idPaisIso);
        if (!pais.isEmpty()) t.append(tr(" • registrado em "," • registered in "," • registrado en ")).append(pais);
        return t.toString();
    }
    // Clima NOAA do aeroporto de destino (cache 30 min, traduzido).
    void prepararClima(Aviao a) {
        if (a == null || exemplo || a.rotaAeroportos == null || a.rotaAeroportos.size() < 2) return;
        Aeroporto dest = a.rotaAeroportos.get(a.rotaAeroportos.size() - 1);
        final String icao = dest.icao == null ? "" : dest.icao.trim().toUpperCase(Locale.ROOT);
        if (icao.length() != 4) return;
        long agora = System.currentTimeMillis();
        Long expira = cacheClimaExpira.get(icao);
        if (expira != null && agora < expira) return;
        if (!climaEmConsulta.add(icao)) return;
        if (!executarSeguro(prioridadeExec, () -> {
            String textoClima = "";
            try {
                RespostaHttp resp = baixarResposta(
                    "https://aviationweather.gov/api/data/metar?ids=" + icao + "&format=json", 8000);
                if (resp.codigo == 200) {
                    JSONArray arr = new JSONArray(resp.corpo);
                    if (arr.length() > 0) textoClima = traduzirMetar(arr.optJSONObject(0));
                }
            } catch (Throwable ignored) {
            } finally {
                climaEmConsulta.remove(icao); // finally sempre (P1-1)
            }
            cacheClima.put(icao, textoClima);
            cacheClimaExpira.put(icao, System.currentTimeMillis() + 30 * 60 * 1000L);
            limitarCache(cacheClima, 200);
            limitarCache(cacheClimaExpira, 200);
            postSeguro(() -> { if (!destruido && selecionado != null) mostrarDetalhe(); });
        })) climaEmConsulta.remove(icao);
    }
    String traduzirMetar(JSONObject m) {
        if (m == null) return "";
        // Guarda campos crus; tradução monta na hora no idioma da tela.
        return m.optString("temp","") + "|" + m.optString("wdir","") + "|"
            + m.optString("wspd","") + "|" + m.optString("visib","") + "|"
            + m.optString("wxString","") + "|" + m.optString("cover","") + "|"
            + m.optString("fltCat","");
    }
    String textoClima(Aviao a) {
        if (a.rotaAeroportos == null || a.rotaAeroportos.size() < 2) return "";
        Aeroporto dest = a.rotaAeroportos.get(a.rotaAeroportos.size() - 1);
        String bruto = cacheClima.get(dest.icao == null ? "" : dest.icao.toUpperCase(Locale.ROOT));
        if (bruto == null || bruto.isEmpty()) return "";
        String[] f = bruto.split("\\|", -1);
        if (f.length < 7) return "";
        StringBuilder t = new StringBuilder();
        t.append("\n🌤️ ").append(tr("Clima no destino","Weather at destination","Clima en el destino"));
        if (!dest.iata.isEmpty()) t.append(" (").append(dest.iata).append(")");
        t.append(": ");
        boolean primeiro = true;
        if (!f[0].isEmpty()) { t.append(f[0]).append("°C"); primeiro = false; }
        if (!f[2].isEmpty()) {
            if (!primeiro) t.append(", ");
            try {
                double kmh = Double.parseDouble(f[2]) * 1.852;
                t.append(tr("vento ","wind ","viento ")).append(fmt(kmh, 0)).append(" km/h");
                if (!f[1].isEmpty() && !"VRB".equals(f[1]))
                    t.append(tr(" de "," from "," de ")).append(cardeal(Double.parseDouble(f[1])));
            } catch (Exception ignored) {}
            primeiro = false;
        }
        if (!f[3].isEmpty()) {
            if (!primeiro) t.append(", ");
            if (f[3].contains("+")) t.append(tr("visibilidade mais de 10 km","visibility over 10 km","visibilidad más de 10 km"));
            else try {
                double km = Double.parseDouble(f[3]) * 1.609;
                t.append(tr("visibilidade ","visibility ","visibilidad ")).append(fmt(km, km < 2 ? 1 : 0)).append(" km");
            } catch (Exception ignored) {}
            primeiro = false;
        }
        String wx = traduzirWx(f[4]);
        if (!wx.isEmpty()) { if (!primeiro) t.append(", "); t.append(wx); primeiro = false; }
        String nuvens = traduzirNuvens(f[5]);
        if (!nuvens.isEmpty()) { if (!primeiro) t.append(", "); t.append(nuvens); }
        return t.toString();
    }
    String traduzirWx(String wx) {
        if (wx == null || wx.trim().isEmpty()) return "";
        String w = wx.toUpperCase(Locale.ROOT);
        java.util.List<String> partes = new ArrayList<>();
        if (w.contains("TS")) partes.add(tr("trovoada","thunderstorm","tormenta"));
        if (w.contains("RA")) partes.add(w.contains("-") ? tr("chuva fraca","light rain","lluvia débil")
                : w.contains("+") ? tr("chuva forte","heavy rain","lluvia fuerte") : tr("chuva","rain","lluvia"));
        if (w.contains("DZ")) partes.add(tr("garoa","drizzle","llovizna"));
        if (w.contains("SN")) partes.add(tr("neve","snow","nieve"));
        if (w.contains("FG")) partes.add(tr("neblina forte","fog","niebla"));
        else if (w.contains("BR")) partes.add(tr("névoa","mist","neblina"));
        if (w.contains("HZ")) partes.add(tr("neblina seca","haze","calima"));
        return String.join(", ", partes);
    }
    String traduzirNuvens(String cover) {
        switch (cover == null ? "" : cover) {
            case "CLR": case "SKC": case "CAVOK": return tr("céu limpo","clear sky","cielo despejado");
            case "FEW": return tr("poucas nuvens","few clouds","pocas nubes");
            case "SCT": return tr("nuvens espalhadas","scattered clouds","nubes dispersas");
            case "BKN": return tr("muito nublado","mostly cloudy","muy nublado");
            case "OVC": return tr("céu fechado","overcast","cielo cubierto");
            default: return "";
        }
    }

    // Tabelas 2.32 (dado aberto, desenho nosso):
    // - Modelos: codigos ICAO Doc 8643 (2614 codigos) agrupados por
    //   formato real: H helicoptero, T turboelice 1-2, U turboelice 4,
    //   P pistao pequeno, 1 jato 1 motor, J jato 2 sob a asa,
    //   R jato 2 atras, 3 jato 3 atras (727/MD11/DC10), W jato
    //   grande 2, 4 jato 4 motores, G generico neutro.
    // - Fusos: aeroporto -> fuso (OpenFlights/OurAirports, 6671 ICAO).
    static final String TIPOS_ICAO =
        "A002=H;A1=P;A10=J;A109=H;A119=H;A122=P;A124=4;A129=H;A139=H;A140=T;A148=J;A149=H;A158=J;A169=H;A178=J;A189=H;A19=P;A19N=J;A20=P;A205=H;A20N=J;A21=P;A210=P;A211=P;A21N=J;A22=P;A223=P;A23=P;A25=P;A251=P;A27=P;A270=S;A29=P;A2RT=H;A3=J;A306=W;A30B=W;A31=P;A310=W;A318=J;A319=J;A320=J;A321=J;A33=P;A332=W;A333=W;A337=W;A338=W;A339=W;A342=4;A343=4;A345=4;A346=4;A35=P;A359=W;A35K=W;A37=J;A388=4;A3ST=W;A4=1;A400=U;A411=P;A5=P;A50=4;A500=P;A504=P;A6=J;A600=H;A660=S;A700=J;A743=J;A748=T;A890=P;A9=P;A900=P;A910=P;AA1=P;AA37=P;AA5=P;AAT3=P;AAT4=P;AB11=P;AB15=P;AB18=P;AB95=P;AC10=H;AC11=P;AC31=H;AC33=H;AC4=P;AC50=P;AC52=P;AC56=P;AC5A=P;AC68=P;AC6L=P;AC72=P;AC80=T;AC90=T;AC95=T;ACAM=P;ACAR=P;ACED=P;ACR2=P;ACRD=P;ACRO=P;ACSR=P;AD20=P;ADEL=H;ADVE=P;ADVN=P;AE45=P;AEA1=P;AERK=P;AEST=P;AFOX=P;AG02=P;AG04=P;AG1=H;AG10=P;AG14=P;AG60=U;AGSH=P;AI10=P;AIGT=P;AIRD=P;AIRL=P;AJ27=J;AJET=J;AKNC=T;AKOY=P;AKRO=P;ALBU=P;ALC1=P;ALGR=P;ALH=H;ALIG=P;ALIZ=S;ALO2=H;ALO3=H;ALPI=P;ALSL=P;ALTO=P;AM3=P;AMX=1;AN12=U;AN2=P;AN22=U;AN24=T;AN26=T;AN28=T;AN3=S;AN30=T;AN32=T;AN38=T;AN70=U;AN72=J;AN8=T;ANDR=P;ANGL=P;ANKA=P;ANSN=P;ANST=H;AP20=P;AP22=P;AP24=P;AP26=P;AP28=P;AP32=P;AP36=P;APM2=P;APM3=P;APM4=P;APUP=P;AR1=H;AR11=P;AR15=P;AR50=P;AR5T=P;AR65=P;AR6T=P;ARES=1;ARV1=P;ARVA=T;ARWF=P;AS02=P;AS14=P;AS16=P;AS2T=S;AS32=H;AS3B=H;AS50=H;AS55=H;AS65=H;AS80=P;ASDR=P;ASO4=P;ASO5=P;ASOX=P;ASTO=P;ASTR=R;AT1=P;AT2P=P;AT3=J;AT3P=P;AT3T=S;AT43=T;AT44=T;AT45=T;AT46=T;AT5P=P;AT5T=S;AT6T=S;AT72=T;AT73=T;AT75=T;AT76=T;AT8T=S;ATAC=P;ATIS=P;ATL=P;ATLA=T;ATTL=P;AU11=P;AUJ2=P;AUJ4=P;AURA=P;AUS3=P;AUS4=P;AUS5=P;AUS6=P;AUS7=P;AUS9=P;AV68=P;AVAM=P;AVID=P;AVIN=P;AVTR=P;AXE=P;B06=H;B06T=H;B1=4;B103=P;B105=H;B14A=P;B14B=P;B14C=P;B150=H;B17=P;B18T=T;B190=T;B2=4;B209=P;B21=J;B212=H;B214=H;B222=H;B23=P;B230=H;B23E=P;B24=P;B25=P;B26=P;B26M=P;B29=P;B305=H;B350=T;B360=P;B36T=S;B37M=J;B38M=J;B39M=J;B3XM=J;B407=H;B412=H;B427=H;B429=H;B430=H;B461=4;B462=4;B463=4;B47G=H;B47J=H;B47T=H;B505=H;B52=4;B525=H;B58T=P;B60=P;B609=T;B60T=T;B701=4;B703=4;B712=R;B720=4;B721=3;B722=3;B732=J;B733=J;B734=J;B735=J;B736=J;B737=J;B738=J;B739=J;B741=4;B742=4;B743=4;B744=4;B748=4;B74R=4;B74S=4;B752=J;B753=J;B762=W;B763=W;B764=W;B772=W;B773=W;B778=W;B779=W;B77L=W;B77W=W;B788=W;B789=W;B78X=W;BA11=J;BABY=H;BARC=P;BASS=P;BBAT=P;BBIR=P;BCA3=P;BCAT=P;BCMP=P;BCS1=J;BCS3=J;BD10=1;BD17=P;BD4=P;BD5=P;BD5J=1;BD5T=S;BDOG=P;BE10=T;BE12=T;BE17=P;BE18=P;BE19=P;BE20=T;BE22=S;BE23=P;BE24=P;BE30=T;BE32=T;BE33=P;BE35=P;BE36=P;BE40=R;BE4W=J;BE50=P;BE55=P;BE56=P;BE58=P;BE60=P;BE65=P;BE70=P;BE76=P;BE77=P;BE80=P;BE88=P;BE95=P;BE99=T;BE9L=T;BE9T=T;BEA5=P;BEAR=P;BELF=U;BER2=J;BER4=J;BETA=P;BEVR=P;BF19=P;BFIT=P;BILO=P;BIPL=P;BIRD=P;BISC=P;BK17=H;BKUT=P;BL11=P;BL17=P;BL19=P;BL8=P;BLBU=P;BLCF=4;BLEN=P;BLKS=P;BLSA=P;BM6=P;BMAN=P;BN2P=P;BN2T=T;BO40=P;BOBC=P;BOLT=P;BOOM=P;BORY=P;BPAT=P;BPUM=P;BR14=P;BR23=P;BR54=H;BR60=P;BR61=P;BR8=P;BRAV=P;BRB2=H;BREZ=P;BROU=P;BS60=T;BSTP=H;BSWN=P;BT36=P;BT7=1;BTB2=P;BTB3=P;BTUB=P;BU20=P;BU31=P;BU33=P;BU81=P;BUC=J;BUCA=P;BUSH=P;BW60=P;BW6T=P;BX2=P;C02T=T;C04T=T;C06T=S;C07T=S;C1=J;C101=1;C10T=S;C119=P;C120=P;C123=P;C130=U;C135=4;C140=P;C14T=T;C15=4;C150=P;C152=P;C160=T;C162=P;C17=4;C170=P;C172=P;C175=P;C177=P;C180=P;C182=P;C185=P;C188=P;C190=P;C195=P;C2=T;C205=P;C206=P;C207=P;C208=S;C210=P;C212=T;C21T=T;C22J=J;C240=P;C25A=R;C25B=R;C25C=R;C25M=R;C270=P;C27J=T;C295=T;C303=P;C306=P;C309=P;C30J=U;C310=P;C311=P;C320=P;C335=P;C336=P;C337=P;C340=P;C365=S;C402=P;C404=P;C408=T;C411=P;C414=P;C42=P;C421=P;C425=T;C441=T;C46=P;C500=R;C501=R;C510=J;C525=J;C550=R;C551=R;C55B=R;C560=R;C56X=R;C5M=4;C650=J;C680=R;C68A=R;C700=J;C72R=P;C750=R;C77R=P;C82=P;C82R=P;C82S=P;C82T=P;C919=J;C97=P;CA12=S;CA19=P;CA1P=P;CA1T=S;CA25=P;CA3=P;CA4=P;CA41=P;CA6=P;CA61=P;CA65=P;CA7P=P;CA7T=S;CA8=S;CA9=S;CABI=S;CABN=P;CAD2=P;CAD4=P;CAML=P;CAMP=P;CAN4=P;CAPL=P;CAR=P;CARV=P;CASS=P;CAT=P;CAT1=P;CAT2=P;CAW=P;CB1=P;CC11=P;CC19=P;CD2=T;CDC6=P;CDUS=H;CDW1=P;CE15=P;CE22=P;CE23=P;CE25=P;CE27=P;CE43=P;CEL5=P;CELR=P;CENT=P;CFRE=P;CG3=P;CGAN=P;CH10=P;CH12=H;CH14=H;CH15=P;CH18=P;CH20=P;CH25=P;CH2T=P;CH3=P;CH30=P;CH40=P;CH50=P;CH60=P;CH62=P;CH64=P;CH65=P;CH7=H;CH70=P;CH75=P;CH7A=P;CH7B=P;CH80=P;CHAN=P;CHCS=P;CHIC=P;CHIF=H;CHIN=P;CHIP=P;CHP2=P;CHR1=P;CHR4=P;CHSY=H;CICA=P;CJ1=P;CJ6=P;CKUO=J;CL2P=P;CL2T=T;CL30=R;CL35=R;CL41=1;CL4G=U;CL60=R;CLA=P;CLB1=P;CLBR=P;CLD2=H;CLDS=P;CLON=H;CMA3=P;CMAS=P;CMD1=H;CMDE=H;CMDT=H;CN12=P;CN35=T;CNBR=J;CNDR=T;CNUK=P;CO50=P;COAR=P;COBR=P;COL3=P;COL4=P;COLT=P;COMU=H;CONI=P;COOT=P;CORO=P;CORR=P;CORS=P;CORV=P;COUG=P;COUR=P;COY2=P;COZJ=1;COZY=P;CP10=P;CP13=P;CP20=P;CP21=P;CP22=P;CP23=P;CP30=P;CP32=P;CP60=P;CP65=P;CP75=P;CP80=P;CP90=P;CPNA=P;CPUP=P;CR10=P;CRBN=P;CRER=P;CRES=S;CRIO=P;CRJ1=R;CRJ2=R;CRJ7=R;CRJ9=R;CRJX=R;CRUZ=P;CT4=P;CTAH=P;CTLN=P;CUB2=P;CUCA=P;CUDA=P;CULP=P;CULV=P;CULX=P;CVLP=P;CVLT=T;CX5=P;CYGT=P;D1=P;D11=P;D139=P;D140=P;D150=P;D18=P;D201=P;D21=P;D228=T;D24=P;D25=P;D250=P;D253=P;D28D=P;D28T=T;D31=P;D328=T;D39=P;D4=P;D5=P;D5TU=P;D6=P;D6CR=P;D7=P;D8=P;DA2=P;DA36=P;DA40=P;DA42=P;DA5=P;DA50=P;DA62=P;DAHU=P;DAKH=P;DAL1=P;DAL4=P;DAL5=P;DART=P;DC10=3;DC2=P;DC3=P;DC3S=P;DC3T=T;DC4=P;DC6=P;DC7=P;DC86=4;DC87=4;DC91=R;DC92=R;DC93=R;DC94=R;DC95=R;DDUC=P;DEAG=H;DEFI=P;DF10=P;DF1M=P;DF2=P;DF3=P;DFL6=P;DFLY=P;DG15=P;DH2T=S;DH3T=S;DH4T=T;DH60=P;DH80=P;DH82=P;DH83=P;DH84=P;DH85=P;DH87=P;DH88=P;DH89=P;DH8A=T;DH8B=T;DH8C=T;DH8D=T;DH90=P;DH94=P;DHA3=P;DHC1=P;DHC2=P;DHC3=P;DHC4=P;DHC5=T;DHC6=T;DHC7=U;DIES=P;DIMO=P;DJIN=H;DNGO=S;DO27=P;DO28=P;DOCX=P;DON=P;DOVE=P;DR1=P;DR10=P;DR22=P;DR30=P;DR40=P;DRAG=H;DRIF=P;DRTG=P;DSA1=P;DSK=P;DSLK=P;DT45=S;DTA1=P;DTA2=P;DUB2=P;DUCE=P;DUR5=P;DV1=P;DV2=P;DV20=P;DW1=P;DWD2=P;DYH2=H;DYH3=H;E110=T;E120=T;E121=T;E135=R;E145=R;E170=J;E190=J;E195=J;E2=T;E200=P;E230=P;E275=J;E290=J;E295=J;E2CB=P;E300=P;E314=S;E350=S;E35L=R;E390=J;E3CF=4;E3TF=4;E400=P;E45X=R;E500=S;E50P=J;E530=J;E545=J;E550=J;E55P=J;E6=4;E737=J;E75L=J;E75S=J;E767=W;EA40=1;EA50=R;EAEA=P;EAGL=P;EAGX=P;EBOY=P;EC20=H;EC25=H;EC30=H;EC35=H;EC45=H;EC55=H;EC6=P;EC75=H;ECHO=P;EDGE=P;EDGT=P;EF2=P;EFAN=P;EFOX=P;EFUS=P;EGL3=H;EGRT=S;EH10=H;" +
        "EL10=H;EL20=P;ELA7=H;ELF=P;ELPS=P;ELSP=P;ELST=P;ELTO=H;ELTR=P;EM10=1;EM11=P;EN28=H;EN48=H;EP9=P;EPER=P;EPIC=S;EPX1=P;ERAC=P;ERCO=P;ES11=H;ES13=P;ESCA=S;ESCP=P;ETAR=1;EUFI=J;EUPA=P;EURT=P;EV55=T;EV97=P;EVAN=P;EVOP=P;EVOT=S;EVSS=P;EX5T=S;EXEC=H;EXEJ=H;EXNG=P;EXPL=H;EXPR=P;EZFL=P;EZFT=P;EZHV=P;EZKC=P;F1=J;F100=J;F104=1;F117=J;F13=P;F14=J;F15=J;F156=P;F16=1;F18H=J;F18S=J;F1FV=P;F2=1;F22=J;F260=P;F26T=S;F27=T;F28=J;F2TH=R;F30=P;F35=1;F3F=P;F4=J;F402=S;F406=T;F41E=P;F421=S;F5=J;F50=T;F5SA=J;F60=T;F600=T;F7=P;F70=J;F8=1;F86=1;F8L=P;F900=3;F9F=1;FA01=P;FA02=P;FA03=P;FA04=P;FA10=R;FA11=P;FA20=R;FA24=P;FA50=3;FA62=P;FA6X=R;FA7X=3;FA8X=3;FAET=P;FALC=P;FALM=P;FANL=P;FANT=S;FB1A=P;FB1B=P;FB5=P;FBA2=P;FC1=1;FD2E=P;FDCT=P;FDF2=P;FDMC=P;FE51=P;FEST=P;FFLY=P;FG01=P;FGT=P;FH11=H;FIBO=P;FIKD=P;FIKE=P;FINC=P;FJ10=J;FJR3=P;FK12=P;FK14=P;FK9=P;FL3=P;FL53=P;FL54=P;FL55=P;FLAM=P;FLCO=P;FLE2=P;FLE7=P;FLIZ=P;FLSH=P;FLSS=P;FM25=P;FMGO=P;FN33=P;FNKB=P;FOOF=P;FORT=P;FOUG=J;FOX=P;FOXT=P;FRBD=P;FREE=P;FREL=H;FRNT=P;FRON=P;FRYB=P;FS35=P;FS51=P;FT30=P;FU24=P;FURY=P;FUSI=P;FW02=P;FW44=P;FW90=P;FWSB=P;FX1=P;G1=P;G109=P;G115=P;G120=P;G12T=S;G140=S;G150=J;G159=T;G15T=P;G160=S;G164=P;G180=P;G200=P;G202=P;G21=P;G21M=P;G21T=T;G222=T;G280=J;G2CA=H;G2GL=1;G2T1=P;G3=P;G44=P;G46=P;G4SG=1;G59=P;G64T=S;G70=P;G73=P;G73T=T;G800=P;G91=1;G96=P;G97=P;GA10=S;GA20=P;GA3C=J;GA4C=J;GA5C=J;GA6C=J;GA7=P;GA7C=J;GA8=P;GA8C=J;GABR=P;GALX=J;GANT=T;GAUN=P;GAVI=P;GAZL=H;GB1=P;GBSP=P;GC1=P;GDUK=P;GEMI=P;GENI=P;GEPE=P;GJ11=1;GL5T=R;GL7T=R;GLAD=P;GLAS=P;GLEX=R;GLF2=R;GLF3=R;GLF4=R;GLF5=R;GLF6=R;GLSP=P;GLST=P;GLTU=S;GM17=S;GMGC=P;GNAT=1;GOBU=H;GOLF=P;GOOS=P;GP1=P;GP3=P;GP4=P;GPRO=P;GR51=S;GRFN=P;GRIF=P;GRIZ=S;GSIS=P;GSPN=J;GUEP=P;GURI=P;GX=P;GY10=P;GY20=P;GY30=P;GY80=P;H111=P;H12T=H;H160=H;H2=H;H202=P;H207=P;H21=H;H25A=R;H25B=R;H25C=R;H269=H;H40=P;H43A=H;H43B=H;H46=H;H47=H;H500=H;H53=H;H53S=H;H60=H;H64=H;HA2=H;HA31=P;HA4T=J;HAHU=P;HANS=P;HAR=1;HAW3=H;HAWK=1;HB21=P;HB23=P;HB3=P;HCAT=P;HD34=P;HDJT=R;HEAD=P;HERN=P;HF20=J;HI27=P;HIGH=P;HIND=P;HL2=P;HLC4=P;HLD4=P;HM38=P;HN70=P;HORN=P;HORZ=P;HR10=P;HR20=P;HRM9=P;HRNT=P;HROC=P;HRON=P;HSMT=H;HT16=1;HT2=P;HT36=1;HT40=S;HU1=P;HU2=P;HUCO=H;HUML=P;HUNT=1;HURI=P;HURK=S;HUSK=P;HW4P=H;HW4T=H;HX2=H;HYPR=P;I103=P;I112=T;I114=T;I115=P;I11B=P;I153=P;I15B=P;I16=P;I22=1;I23=P;I3=P;I66=P;IA46=P;IA58=T;IA63=1;IFUR=P;IL14=P;IL18=U;IL28=J;IL38=U;IL62=4;IL76=4;IL86=4;IL96=4;IMPU=P;INCQ=P;INEC=P;INEX=P;INTG=P;ION=P;IP06=P;IP10=P;IP26=P;IP6A=P;IPAN=P;IR22=P;IR23=P;IR24=P;IR25=S;IR27=P;IR28=P;IR46=P;IR99=1;IRBS=P;IS2=H;IS28=P;ISAT=P;ISPT=P;J1=P;J10=1;J177=P;J2=P;J20=J;J3=P;J300=P;J328=J;J4=P;J400=P;J40E=P;J4B2=H;J5=P;J600=P;J8A=J;J8B=J;JAB2=P;JAB4=P;JABI=P;JACE=P;JAG2=H;JAGR=J;JAJ5=P;JAJ6=P;JARO=P;JAS4=P;JAST=1;JB15=P;JC01=P;JC02=P;JCOM=J;JCRU=S;JD2=P;JDOE=P;JE2=H;JFOX=P;JH7=J;JK05=P;JL9=1;JN76=P;JPM1=P;JPRO=1;JRC1=P;JRO=H;JS3=T;JS31=T;JS32=T;JS41=T;JSX=1;JT2=P;JU52=P;JUN1=P;JUN2=P;JUNR=P;JUPI=P;K100=S;K126=H;K209=H;K226=H;K35E=4;K35R=4;K50=1;K51=P;K8=1;K900=S;KA25=H;KA26=H;KA27=H;KA50=H;KA52=H;KA62=H;KAAN=J;KAK1=P;KAK2=P;KAK3=P;KAT3=S;KATB=P;KATR=P;KC2=W;KE3=4;KEHA=P;KELA=P;KELD=P;KERO=P;KEST=S;KF21=J;KFAB=P;KFAS=P;KFIR=1;KFIS=P;KH4=H;KIS2=P;KIS4=P;KITH=P;KITI=P;KK60=P;KL07=P;KL10=P;KL25=P;KL35=P;KLBR=P;KM2=P;KMAX=H;KNTW=P;KOLL=P;KP2=P;KP5=P;KR1=P;KR2=P;KR21=P;KR30=P;KR31=P;KR34=P;KRAG=P;KRAH=P;KRIC=P;KSTK=P;KT1=S;KTOO=P;KZ2=P;KZ3=P;KZ4=P;KZ7=P;KZ8=P;KZLA=1;L10=P;L101=3;L11=P;L11E=P;L12=P;L13=P;L13M=P;L13S=P;L14=P;L15=J;L159=1;L18=P;L181=P;L188=U;L200=P;L29=1;L29A=4;L29B=4;L37=P;L380=P;L39=1;L4=P;L40=P;L410=T;L5=P;L59=1;L6=P;L60=P;L610=T;L70=P;L8=P;L90=S;LA25=P;LA4=P;LA60=P;LA6T=S;LA8=P;LACO=P;LAKR=P;LAKX=P;LAMA=H;LANC=P;LAR1=1;LARK=P;LAST=P;LBUG=P;LCA=1;LCB=P;LCH=H;LCR=P;LEG2=P;LEGD=P;LESP=P;LEV2=P;LEV4=P;LGEZ=P;LGND=P;LH10=P;LIBE=P;LION=P;LJ23=R;LJ24=R;LJ25=R;LJ28=R;LJ31=R;LJ35=R;LJ40=R;LJ45=R;LJ55=R;LJ60=R;LJ70=R;LJ75=R;LM5=P;LM5X=P;LM7=P;LMC1=P;LMK1=P;LN27=P;LN3=P;LNC2=P;LNC4=P;LNCE=P;LNP4=S;LNT4=S;LOCA=P;LOVE=P;LP1=P;LR2T=H;LS2=P;LSTR=P;LTNG=J;LUL5=P;LUL6=P;LUL7=P;LUL8=P;LW20=P;LW40=P;LWIN=P;LX32=P;LX34=P;LXR=P;LYNX=H;LYSA=P;M10=P;M101=S;M106=P;M108=P;M110=P;M15=1;M17=1;M18=P;M18T=S;M2=P;M200=P;M20P=P;M20T=P;M21=P;M212=P;M22=P;M24=P;M26=P;M28=T;M2HK=P;M308=P;M326=1;M339=1;M345=1;M346=J;M36J=P;M4=P;M404=P;M5=P;M55=J;M6=P;M600=S;M7=P;M700=S;M74=H;M7T=S;M8=P;M9=P;MA1=P;MA5=P;MA60=T;MA6H=T;MAGC=P;MAGI=P;MAGN=P;MAJR=P;MAKO=P;MAMB=P;MAME=P;MAVR=P;MB70=P;MB80=P;MC01=P;MC10=P;MC23=J;MC45=P;MC90=P;MCOU=P;MCOY=P;MCR1=P;MCR4=P;MCRR=P;MCUL=P;MD11=3;MD3=P;MD3R=P;MD52=H;MD60=H;MD81=R;MD82=R;MD83=R;MD87=R;MD88=R;MD90=R;ME08=P;ME09=P;ME62=J;MEAD=P;MEL2=P;MERK=P;MESS=P;METR=J;MF17=P;MG15=1;MG17=1;MG19=J;MG21=1;MG23=1;MG25=J;MG29=J;MG31=J;MG44=J;MGIC=P;MGNM=P;MGUL=P;MH20=H;MH46=P;MI10=H;MI14=H;MI2=H;MI24=H;MI26=H;MI28=H;MI34=H;MI38=H;MI4=H;MI6=H;MI8=H;MIDR=P;MIMP=P;MIMU=P;MIR2=1;MIRA=1;MITE=P;MJ10=P;MJ12=P;MJ1H=P;MJ2=P;MJ4=P;MJ5=P;MJ51=P;MJ53=P;MJ7=P;MJ77=P;MJ8=P;MJ80=P;MJ9=P;MJ90=P;MLER=P;MM14=H;MM16=H;MM19=H;MM21=H;MM22=H;MM24=H;MMAX=H;MMUT=P;MNEX=P;MOCU=P;MOGO=P;MOL1=P;MON2=P;MONA=P;MONI=P;MOR2=P;MOSP=P;MOSQ=P;MOTO=P;MP02=P;MP20=P;MR25=P;MR35=P;MR3T=S;MRAI=P;MRF1=1;MRMD=P;MRTN=P;MS1=P;MS23=P;MS31=P;MS73=P;MS76=J;MSAI=P;MSQ2=P;MT=H;MT2=J;MU2=T;MU23=P;MU30=R;MUS2=P;MVN1=P;MVRK=P;MX10=P;MX1T=P;MX2=P;MX58=P;MX65=P;MX80=P;MXS=P;MY12=P;MY13=P;MYA4=4;MYS4=1;N110=P;N120=P;N219=T;N250=T;N260=T;N262=T;N3=P;N320=P;N340=P;N3N=P;N5A=P;N5B=S;NA40=H;NARN=P;NAVI=P;NC85=P;ND1T=S;NDAC=P;NDAT=P;NDIC=P;NFEX=S;NG4=P;NG5=P;NH90=H;NI28=P;NIBB=P;NIPR=P;NM5=P;NMCU=P;NNJA=P;NOMA=T;NORA=P;NORS=P;NPOR=P;NST6=P;NSTR=P;NT10=P;NXT=P;O1=P;O3=P;OCNR=P;OH1=H;OKHO=H;OM1=P;OMGA=P;OMLA=S;OMSD=P;ONE=P;ONEX=P;OPCA=P;OR10=P;OR12=P;OSCR=P;OVOD=P;OZZI=P;P06T=P;P1=4;P100=P;P130=P;P136=P;P148=P;P149=P;P180=T;P18T=S;P19=P;P1HH=T;P2=P;P208=P;P210=P;P212=P;P220=P;P230=P;P250=P;P25B=P;P27=P;P270=P;P28A=P;P28B=P;P28R=P;P28S=P;P28T=P;P28U=P;P3=U;P32R=P;P32T=P;P337=P;P38=P;P39=P;P40=P;P46T=S;P47=P;P4Y=P;P50=P;P51=P;P57=P;P60=P;P61=P;P63=P;P66P=P;P66T=T;P68=P;P68T=T;P70=P;P750=S;P8=J;P80=P;P" +
        "82=P;PA11=P;PA12=P;PA14=P;PA15=P;PA16=P;PA17=P;PA18=P;PA20=P;PA22=P;PA23=P;PA24=P;PA25=P;PA27=P;PA30=P;PA31=P;PA32=P;PA34=P;PA36=P;PA38=P;PA44=P;PA46=P;PACE=P;PAGO=P;PANT=P;PAR1=P;PAR4=P;PARL=P;PAT4=T;PAUL=P;PAV4=H;PAY1=T;PAY2=T;PAY3=T;PAY4=T;PC12=S;PC21=S;PC24=J;PC6P=P;PC6T=S;PC7=S;PC9=S;PCA2=H;PDIG=P;PEGA=P;PEGZ=P;PELI=P;PEMB=P;PETL=P;PETR=P;PGEE=P;PGK1=P;PHIL=H;PHIX=H;PIAE=P;PIAT=P;PICO=P;PILL=P;PINO=P;PIPA=P;PISI=P;PIT4=P;PIVE=P;PIVI=P;PK11=P;PK15=P;PK18=P;PK21=P;PK23=P;PK25=P;PKAN=P;PL1=P;PL12=P;PL2=P;PL4=P;PL9=P;PLUS=P;PNR2=P;PNR3=P;PNR4=P;PNTH=P;PO2=P;PO60=P;POLI=P;PONY=P;PP2=P;PP3=P;PPRO=P;PRBP=P;PRBR=P;PRCE=P;PREN=P;PRET=P;PREX=P;PRIM=P;PRM1=R;PROC=P;PROT=P;PROW=P;PRPR=P;PRTS=J;PRXT=S;PSTM=P;PSW4=H;PT22=P;PT70=P;PT80=P;PTMS=P;PTS1=P;PTS2=P;PTSS=P;PULR=P;PULS=P;PUMA=H;PUP=P;PURS=P;PUSH=P;PVTR=S;PZ01=P;PZ02=P;PZ04=P;PZ06=P;PZ12=P;PZ3T=S;PZ4M=P;PZ6T=S;Q01=P;Q1=P;Q25=1;Q28=1;Q4=1;Q5=J;Q58=1;Q9=S;QAIL=P;QALT=P;QIC2=P;QR01=P;QUAS=P;QUIC=P;R100=P;R109=P;R11=P;R12=P;R135=4;R185=P;R2=P;R200=P;R22=H;R300=P;R4=H;R44=H;R66=H;R721=3;R722=3;R90F=P;R90R=P;R90T=S;RA14=P;RA17=P;RAF2=H;RAID=P;RAIL=P;RALL=P;RANG=P;RARO=P;RAV3=P;RAV5=P;RAZM=P;RBEL=P;RC3=P;RC70=P;RCAL=P;RD03=P;RD20=P;RDH2=P;RELI=P;RENE=P;REV6=H;RF10=P;RF3=P;RF4=P;RF47=P;RF5=P;RF6=P;RF9=P;RFAL=J;RGNT=P;RISN=P;RJ03=P;RJ1H=4;RJ70=4;RJ85=4;RK3=P;RK5=P;RLU1=P;RMOU=H;RNGR=P;RODS=P;ROND=P;ROSE=P;RP1=H;RPUP=H;RS12=P;RS18=P;RS20=P;RS21=P;RTA4=P;RUBI=P;RV10=P;RV12=P;RV14=P;RV15=P;RV3=P;RV4=P;RV4T=S;RV6=P;RV7=P;RV8=P;RV9=P;RVAL=H;RVST=P;RW19=P;RW20=P;RW22=P;RW26=P;RW3=P;RYSA=T;RYST=P;S05F=P;S05R=P;S1=P;S10=P;S108=P;S11=P;S12=P;S122=P;S15S=P;S15U=P;S160=P;S200=1;S202=P;S208=P;S21=P;S211=1;S223=P;S22T=P;S274=H;S278=H;S285=H;S2P=P;S2T=T;S3=J;S330=H;S355=P;S360=H;S37=J;S38=P;S39=P;S4=P;S400=P;S401=1;S434=H;S45=P;S450=P;S51=H;S51D=P;S52=H;S522=P;S55P=H;S55T=H;S58P=H;S58T=H;S6=P;S601=J;S61=H;S61R=H;S62=H;S64=H;S65C=H;S716=1;S76=H;S900=P;S92=H;S97=H;SA02=P;SA03=P;SA04=P;SA05=P;SA10=P;SA11=P;SA2=P;SA20=P;SA3=P;SA30=P;SA37=P;SA38=P;SA50=P;SA6=P;SA6E=S;SA7=P;SA70=P;SA75=P;SA8T=T;SAB2=P;SABA=P;SABW=P;SACE=P;SACR=P;SAFF=P;SAH1=P;SAKO=P;SALB=P;SAM=P;SAND=P;SAPH=P;SASH=P;SASP=P;SASY=P;SATA=J;SAVA=P;SAVG=P;SB05=J;SB1=H;SB20=T;SB29=1;SB32=1;SB35=1;SB37=1;SB7=P;SB91=P;SBD=P;SBLS=P;SBOY=P;SBR1=R;SBR2=R;SC01=P;SC7=T;SCAM=P;SCEP=P;SCII=H;SCOM=P;SCOR=H;SCOU=H;SCRO=P;SCTR=P;SCUB=P;SCW1=P;SD2=P;SD4=P;SDUS=P;SE1=P;SE5A=P;SE5R=P;SEAT=S;SEAW=P;SERA=P;SF2=P;SF23=P;SF24=P;SF25=P;SF28=P;SF31=P;SF34=T;SF35=P;SF36=P;SF50=1;SG37=P;SG70=P;SG92=S;SGCD=1;SGEF=1;SGRA=P;SGUP=U;SH09=H;SH33=T;SH36=T;SH4=H;SH5=U;SHAC=P;SHAW=1;SHEA=P;SHEK=P;SHER=P;SHOE=P;SHOP=P;SHOR=P;SHRA=P;SHRK=P;SHRT=S;SIDE=P;SIGM=P;SILH=P;SIRA=P;SJ30=R;SK10=P;SK70=P;SKAR=P;SKIF=P;SKIM=P;SKRA=P;SKYC=P;SKYO=P;SKYR=P;SL1=P;SL39=P;SL90=P;SLCH=4;SLG2=P;SLG4=P;SLH4=P;SLK3=P;SLK5=P;SM01=P;SM19=S;SM20=S;SM60=P;SM92=P;SMAX=P;SMB2=1;SNAD=H;SNAP=P;SNGY=P;SNOS=P;SNS2=P;SNS7=P;SNS9=P;SOKL=P;SONX=P;SORA=P;SP20=P;SP33=J;SP55=P;SP6E=P;SP7=P;SP91=P;SP95=P;SPA2=P;SPAR=P;SPDR=P;SPGY=H;SPHA=H;SPIR=P;SPIT=P;SPKR=P;SPOR=P;SPR2=P;SPRT=P;SPST=P;SPUP=P;SQ2T=P;SQES=P;SR01=P;SR20=P;SR22=P;SRAC=P;SRAI=P;SRAS=P;SRAY=P;SREY=P;SS2=G;SS2P=P;SS2T=S;SSAB=1;SSC=H;SSTL=P;SSTM=P;ST1=P;ST10=P;ST3=P;ST30=P;ST4=P;ST6=P;ST60=P;ST75=P;ST87=P;STAL=P;STAR=T;STAT=S;STCH=P;STFF=P;STG2=P;STIL=P;STLN=S;STOR=P;STRA=P;STRE=P;STRI=P;STRK=1;STRM=P;STST=P;SU17=1;SU24=J;SU25=J;SU26=P;SU27=J;SU29=P;SU31=P;SU38=P;SU57=J;SU7=1;SU80=T;SU95=J;SUBA=P;SUCO=H;SURN=H;SUSO=P;SV4=P;SVNH=P;SW18=P;SW2=T;SW3=T;SW4=T;SWAK=P;SWAT=P;SWFT=1;SWIN=P;SWOR=P;SX30=P;SYCA=H;SYMP=P;SYNC=P;SZ45=P;T1=1;T10=P;T101=S;T134=J;T154=3;T160=4;T18=P;T19=P;T2=J;T204=J;T206=P;T210=P;T211=P;T22M=J;T250=P;T28=P;T30=P;T33=1;T334=J;T34P=P;T34T=S;T35=P;T37=J;T38=J;T4=J;T40=P;T411=P;T415=P;T419=P;T5=S;T50=P;T51=P;T5YY=J;T6=P;T7=S;TA15=P;TA16=P;TA20=P;TAGO=P;TAIL=P;TAMP=P;TARO=P;TARR=P;TAYA=P;TAYB=P;TAYD=P;TB05=P;TB20=P;TB21=P;TB30=P;TB31=S;TBEE=P;TBM=P;TBM7=S;TBM8=S;TBM9=S;TBR3=P;TC2=P;TCAT=P;TCOU=P;TD1=P;TD2=S;TD3=P;TEAL=P;TERM=P;TERR=P;TEX2=S;TEXA=P;TF19=P;TF21=P;TF22=P;TFOC=P;TFUN=P;TIAD=P;TIGR=H;TIJU=P;TIPB=P;TJET=J;TL20=P;TL30=P;TLEG=S;TM5=P;TMOT=P;TMUS=P;TNAV=P;TNDR=P;TOBA=P;TOOT=P;TOR=J;TOUR=P;TOXO=P;TP40=P;TPIL=S;TPIN=P;TR20=P;TR55=P;TRAL=P;TRAP=P;TRBA=P;TRDO=P;TRF1=P;TRIM=P;TRIS=P;TRMA=P;TRWN=P;TS11=1;TS8=P;TSPT=P;TSTN=P;TSTR=H;TTRS=P;TTWO=P;TU16=J;TU22=J;TU95=U;TUCA=S;TUCR=P;TUCT=S;TUL3=P;TUTR=P;TVL4=P;TVLB=P;TWEN=P;TWIR=P;TWST=P;TZRV=1;U15=P;U16=P;U2=1;U21=T;U22=P;UBAT=P;UF10=P;UF13=P;UFHT=H;UH1=H;UH12=H;UH1Y=H;UL10=P;UL20=P;UL2F=P;UL39=P;UL45=P;ULTR=P;ULTS=H;UM18=H;UNIV=P;URRA=P;US2=U;UT60=P;UT65=P;UT66=P;UT75=P;UU12=P;V1=T;V10=T;V22=T;V221=P;V252=P;V280=T;V322=P;V351=P;V452=S;V500=H;VALI=P;VAMP=1;VANT=1;VAUT=J;VELO=P;VELT=P;VEZE=P;VF35=1;VF60=S;VG3T=P;VGUL=P;VIMA=P;VIPJ=1;VIPR=P;VIX=P;VIXN=P;VJ22=P;VK3P=P;VK3T=S;VL3=P;VL3T=S;VLOT=S;VLTT=T;VM1=P;VNOM=1;VNTR=P;VO10=P;VOL2=P;VP2=P;VR20=P;VR7=P;VSON=P;VTOR=T;VTRA=P;VTUR=P;VUT1=P;VVIG=P;VW10=P;VWIT=P;W11=P;W135=4;W201=P;W3=H;W5BC=P;W62T=S;WA40=P;WA41=P;WA42=P;WA50=P;WA80=P;WAC9=P;WACA=P;WACC=P;WACD=P;WACE=P;WACF=P;WACG=P;WACM=P;WACN=P;WACO=P;WACT=P;WAIX=P;WASP=H;WB57=J;WBOO=P;WCAT=P;WDEX=P;WESX=H;WF4U=P;WFOC=P;WFUR=P;WH1=P;WH4=S;WHAT=P;WHIL=P;WHIT=P;WHK2=4;WICH=P;WILT=P;WIND=P;WINE=P;WIRR=P;WISP=P;WLBY=P;WM2=P;WOPU=P;WP40=P;WP47=P;WS22=P;WSP=P;WT10=P;WT9=P;WUSH=P;WW1=P;WW23=J;WW24=R;WX35=P;WZ10=H;WZER=P;X2=H;X3=H;X47B=1;X49=H;X59=1;XA41=P;XA42=P;XA85=P;XAIR=P;XB1=3;XL2=P;XNON=H;XNOS=P;Y11=P;Y112=P;Y12=T;Y12F=T;Y130=J;Y18T=P;Y20=4;YA1=P;YAK3=P;YAK9=P;YALE=P;YARR=P;YAST=P;YC12=P;YK11=P;YK12=P;YK18=P;YK28=J;YK30=1;YK40=3;YK42=3;YK50=P;YK52=P;YK53=P;YK54=P;YK55=P;YK58=P;YL15=P;YNHL=H;YS11=T;YUKN=P;YUNO=P;YURO=J;Z22=P;Z26=P;Z37P=P;Z37T=S;Z42=P;Z43=P;Z50=P;ZA6=H;ZEFR=H;ZEP2=P;ZEPH=P;ZERO=P;ZIU=P;ZULU=P";
    static final String FUSOS_ICAO =
        "Africa/Abidjan:DIAP,DIBK,DIDL,DIKO,DIMN,DISP,DIYO|Africa/Accra:DGAA,DGLE,DGLW,DGSI,DGSN,DGTK|Africa/Addis_Ababa:HAAB,HAAL,HAAM,HAAX,HABC,HABD,HABE,HADC,HADD,HADM,HADR,HADT,HAGB,HAGM,HAGN,HAGO,HAGR,HAHM,HAHU,HAJJ,HAJM,HAKD,HALA,HALL,HAMA,HAMK,HAMT,HASO,HATP|Africa/Algiers:DAAB,DAAD,DAAE,DAAG,DAAJ,DAAK,DAAN,DAAP,DAAQ,DAAS,DAAT,DAAV,DAAY,DAAZ,DABB,DABC,DABS,DABT,DAFH,DAFI,DAOB,DAOE,DAOF,DAOI,DAOL,DAON,DAOO,DAOR,DAOS,DAOV,DATM,DAUA,DAUB,DAUE,DAUG,DAUH,DAUI,DAUK,DAUL,DAUO,DAUT,DAUU,DAUZ|Africa/Asmera:HHAS,HHMS,HHSB|Africa/Bamako:GA46,GABG,GABS,GAGO,GAKY,GAMB,GASK,GATB,GATS|Africa/Bangui:FEFF,FEFT|Africa/Banjul:GBYD|Africa/Bissau:GGCF,GGOV|Africa/Blantyre:FWCL,FWCM,FWKA,FWKG,FWKI,FWLK,FWUU|Africa/Brazzaville:FCBB,FCOO,FCOU,FCPL,FCPP|Africa/Bujumbura:HBBA|Africa/Cairo:HEAL,HEAR,HEAT,HEAX,HEBA,HEBL,HECA,HECW,HEGN,HEGR,HELX,HEMA,HEMK,HEMM,HEOW,HEPS,HESC,HESH,HESN,HETB,HETR|Africa/Casablanca:GMAD,GMAT,GMAZ,GMFB,GMFF,GMFI,GMFK,GMFM,GMFO,GMFU,GMMB,GMMD,GMME,GMMI,GMMN,GMMW,GMMX,GMMY,GMMZ,GMTA,GMTN,GMTT|Africa/Conakry:GUCY,GUFA,GUFH,GUKU,GULB|Africa/Dakar:GOGG,GOGS,GOOK,GOOY,GOSM,GOSS,GOTB,GOTK,GOTT|Africa/Dar_es_Salaam:HTAR,HTBU,HTDA,HTDO,HTIR,HTKA,HTKJ,HTLI,HTLM,HTMA,HTMB,HTMG,HTMP,HTMR,HTMT,HTMU,HTMW,HTPE,HTSN,HTSO,HTSY,HTTB,HTTG,HTZA|Africa/Djibouti:HDAM,HDOB,HDTJ|Africa/Douala:FKKC,FKKD,FKKL,FKKM,FKKN,FKKR,FKKU,FKKV,FKKY,FKYS|Africa/El_Aaiun:GMMA,GMMH,GMML|Africa/Freetown:GFBN,GFBO,GFGK,GFHA,GFKE,GFLL,GFYE|Africa/Gaborone:FBCO,FBFT,FBGZ,FBJW,FBKE,FBKR,FBMN,FBOR,FBSK,FBSP,FBSW,FBTL|Africa/Harare:FVBM,FVBU,FVCP,FVCZ,FVFA,FVHA,FVKB,FVMT,FVMU,FVMV,FVSH,FVSV,FVTL,FVWN|Africa/Johannesburg:FAAB,FAAG,FAAL,FAAN,FABB,FABE,FABL,FABM,FABO,FABR,FACO,FACT,FACV,FADW,FAEL,FAEO,FAFB,FAGC,FAGG,FAGM,FAGR,FAGT,FAGY,FAHA,FAHR,FAHS,FAHV,FAKD,FAKM,FAKN,FAKR,FAKS,FAKU,FAKZ,FALA,FALE,FALI,FALM,FALW,FALY,FAMB,FAMD,FAMG,FAMI,FAMJ,FAMM,FAMN,FAMS,FAMU,FANC,FANS,FANY,FAOB,FAOH,FAOR,FAPE,FAPG,FAPH,FAPI,FAPJ,FAPM,FAPN,FAPP,FAPS,FAPY,FAQT,FARB,FARG,FARS,FASB,FASC,FASD,FASI,FASK,FASS,FASX,FASZ,FATF,FATP,FATT,FATZ,FAUL,FAUP,FAUT,FAVB,FAVG,FAVR,FAVV,FAWB,FAWI,FAWK,FAWM,FAYP,FAZR|Africa/Juba:HSAW,HSMK,HSSJ,HSSM,HSTR,HSWW,HSYE|Africa/Kampala:HUAR,HUEN,HUGU,HUKB,HUKD,HUKT,HUPA,HUSO|Africa/Khartoum:HSAT,HSDN,HSDZ,HSFS,HSGN,HSKA,HSLI,HSNN,HSOB,HSPN,HSSS,HSSW|Africa/Kigali:FZNA,HRYG,HRYR,HRZA|Africa/Kinshasa:FZAA,FZAB,FZAG,FZAI,FZAJ,FZAM,FZBA,FZBI,FZBO,FZBT,FZCA,FZEA,FZEN,FZFD,FZFK,FZFP,FZGA|Africa/Lagos:DNAA,DNAI,DNAK,DNAS,DNBE,DNCA,DNEN,DNGU,DNIB,DNIL,DNIM,DNJO,DNKA,DNKN,DNMA,DNMK,DNMM,DNMN,DNPO,DNSO,DNSU,DNYO,DNZA|Africa/Libreville:FOGK,FOGM,FOGO,FOGQ,FOGR,FOOB,FOOG,FOOH,FOOK,FOOL,FOON,FOOT,FOOY|Africa/Lome:DXNG,DXXX|Africa/Luanda:FNBC,FNBG,FNCA,FNCP,FNCT,FNDU,FNGI,FNHU,FNKU,FNLB,FNLK,FNLU,FNMA,FNME,FNMO,FNNG,FNPA,FNSA,FNSO,FNUB,FNUE,FNUG,FNXA,FNZG|Africa/Lubumbashi:FZIC,FZJH,FZKA,FZKJ,FZMA,FZOA,FZOK,FZQA,FZQM,FZRF,FZSA,FZUA,FZUK,FZVA,FZVS,FZWA|Africa/Lusaka:FLCP,FLKE,FLKS,FLKY,FLLI,FLLS,FLMF,FLMG,FLND,FLSO|Africa/Malabo:FGBT,FGSL|Africa/Maputo:FQBR,FQCB,FQCH,FQIA,FQIN,FQLC,FQLU,FQMA,FQMD,FQMP,FQMR,FQNC,FQNP,FQPB,FQQL,FQSG,FQTT,FQUG,FQVL|Africa/Maseru:FXMM,FXMN,FXMU|Africa/Mbabane:FDMS|Africa/Mogadishu:HCMA,HCMF,HCMH,HCMI,HCMK,HCMM,HCMR,HCMV|Africa/Monrovia:GLCP,GLMR,GLRB|Africa/Nairobi:HKAM,HKBA,HKBR,HKBU,HKEL,HKEM,HKGA,HKGT,HKHB,HKHO,HKIS,HKJK,HKKE,HKKG,HKKI,HKKL,HKKR,HKKT,HKLK,HKLO,HKLU,HKMK,HKML,HKMO,HKMS,HKMY,HKNI,HKNV,HKNW,HKNY,HKRE,HKSB,HKUK,HKWJ|Africa/Ndjamena:FTTA,FTTC,FTTD,FTTJ,FTTN,FTTY|Africa/Niamey:DRRM,DRRN,DRRT,DRZA,DRZD,DRZF,DRZR|Africa/Nouakchott:GQNA,GQND,GQNF,GQNI,GQNK,GQNO,GQNS,GQPA,GQPP,GQPT,GQPZ|Africa/Ouagadougou:DFFD,DFOO|Africa/Porto-Novo:DBBB|Africa/Sao_Tome:FPPR,FPST|Africa/Tripoli:HLFL,HLGD,HLGL,HLGN,HLGT,HLKF,HLLB,HLLM,HLLQ,HLLS,HLLT,HLMB,HLNF,HLON,HLRA,HLTD,HLZA|Africa/Tunis:DTKA,DTMB,DTNH,DTTA,DTTB,DTTD,DTTF,DTTG,DTTI,DTTJ,DTTR,DTTX,DTTZ|Africa/Windhoek:FYGF,FYKM,FYKT,FYLZ,FYMO,FYOA,FYOG,FYOO,FYRU,FYSM,FYTM,FYWB,FYWE,FYWH|America/Adak:PAAK,PADK,PASY|America/Anchorage:PAAL,PAAQ,PABA,PABE,PABI,PABL,PABM,PABR,PABT,PABV,PACD,PACE,PACH,PACI,PACK,PACL,PACM,PACR,PACV,PACY,PACZ,PADE,PADL,PADM,PADQ,PADU,PADY,PAED,PAEE,PAEG,PAEH,PAEI,PAEL,PAEM,PAEN,PAFA,PAFB,PAFE,PAFM,PAFR,PAFS,PAGA,PAGG,PAGH,PAGK,PAGL,PAGM,PAGN,PAGS,PAGT,PAGY,PAHC,PAHL,PAHN,PAHO,PAHP,PAHU,PAHV,PAHX,PAHY,PAIG,PAII,PAIK,PAIL,PAIM,PAIN,PAIW,PAJN,PAJZ,PAKF,PAKH,PAKI,PAKK,PAKN,PAKO,PAKP,PAKT,PAKU,PAKV,PAKW,PAKY,PALB,PALG,PALH,PALJ,PALU,PAMB,PAMC,PAMH,PAMK,PAML,PAMM,PAMO,PAMR,PAMY,PANA,PANC,PANI,PANO,PANR,PANT,PANU,PANV,PANW,PAOB,PAOH,PAOM,PAOO,PAOR,PAOT,PAOU,PAPB,PAPC,PAPE,PAPG,PAPH,PAPK,PAPM,PAPN,PAPR,PAQC,PAQH,PAQT,PARC,PARS,PARY,PASA,PASC,PASD,PASH,PASI,PASK,PASL,PASM,PASN,PASV,PASX,PATC,PATE,PATG,PATJ,PATK,PATL,PATQ,PAUK,PAUN,PAVA,PAVC,PAVD,PAVE,PAVL,PAWB,PAWD,PAWG,PAWI,PAWM,PAWN,PAWR,PAWT,PAYA,PFAK,PFAL,PFCB,PFEL,PFKA,PFKO,PFKT,PFKU,PFKW,PFNO,PFSH,PFTO,PFWS,PFYU,PPIZ|America/Anguilla:TQPF|America/Antigua:TAPA,TAPH|America/Argentina/La_Rioja:SACT,SANL,SANO|America/Argentina/Rio_Gallegos:SAVH,SAWA,SAWC,SAWD,SAWG,SAWJ,SAWP,SAWR,SAWU|America/Argentina/Salta:SAHC,SAHR,SAHS,SAHZ,SASA,SASO,SAST,SAVB,SAVJ,SAVN,SAVS,SAVV,SAZG,SAZN,SAZR,SAZS,SAZW,SAZY|America/Argentina/San_Juan:SANU|America/Argentina/San_Luis:SAOR,SAOU|America/Argentina/Tucuman:SANT|America/Argentina/Ushuaia:SAWE,SAWH|America/Aruba:TNCA|America/Asuncion:SGAS,SGAY,SGCO,SGES,SGIB,SGME,SGPI,SGPJ|America/Barbados:TBPB|America/Belem:SBAA,SBBE,SBCC,SBCJ,SBEK,SBHT,SBIH,SBJC,SBMA,SBMD,SBSN,SBTB,SBTS,SBTU,SDOW,SNDC,SNFX,SNKE,SNOX,SNSW,SNVS|America/Belize:MZBZ,MZSP|America/Blanc-Sablon:CTB6,CTK6,CTT5,CTU5,CYBX,CYHR,CYIF|America/Boa_Vista:SBBV,SBEG,SBGM,SBIC,SBMN,SBMY,SBPV,SBTF,SBTT,SBUA,SBVH,SBYA,SDCG,SSKW,SWBC,SWBR,SWCA,SWEI,SWHT,SWJI,SWKO,SWLB,SWMK,SWMW,SWNA,SWOB,SWPI,SWTP,SWUY|America/Bogota:SKAC,SKAD,SKAR,SKAS,SKBC,SKBG,SKBO,SKBQ,SKBS,SKBU,SKCA,SKCC,SKCD,SKCG,SKCL,SKCO,SKCU,SKCZ,SKEB,SKEJ,SKFL,SKGI,SKGO,SKGP,SKGY,SKGZ,SKIB,SKIP,SKLC,SKLG,SKLM,SKLP,SKLT,SKMD,SKMG,SKMR,SKMU,SKMZ,SKNQ,SKNV,SKOC,SKOT,SKPB,SKPC,SKPD,SKPE,SKPI,SKPP,SKPS,SKPV,SKQU,SKRG,SKRH,SKSA,SKSJ,SKSM,SKSP,SKSV,SKTL,SKTM,SKUC,SKUI" +
        ",SKUL,SKVG,SKVP,SKVV,SKYP|America/Buenos_Aires:SAAJ,SABE,SADF,SADJ,SADL,SADM,SADP,SAEZ,SAZB,SAZC,SAZF,SAZH,SAZI,SAZL,SAZM,SAZO,SAZP,SAZT,SAZV|America/Campo_Grande:SBAT,SBBW,SBCG,SBCR,SBCY,SBPP,SJDB,SJHG,SSDO,SSTL,SWDM,SWFE,SWFX,SWRD,SWSI,SWST|America/Cancun:MMCM,MMCZ,MMIM,MMUN|America/Caracas:SVAC,SVAN,SVAT,SVBC,SVBI,SVBL,SVBM,SVBS,SVCB,SVCD,SVCJ,SVCL,SVCN,SVCO,SVCP,SVCR,SVCS,SVCU,SVCZ,SVED,SVEZ,SVGD,SVGI,SVGU,SVHG,SVIE,SVJC,SVJM,SVLF,SVLO,SVMC,SVMD,SVMG,SVMI,SVMT,SVPA,SVPC,SVPM,SVPR,SVPT,SVRS,SVSA,SVSB,SVSE,SVSJ,SVSO,SVSP,SVSR,SVST,SVSZ,SVTC,SVTM,SVVA,SVVG,SVVL,SVVP|America/Catamarca:SANC,SANI,SAVC,SAVE,SAVR,SAVT,SAVY,SAWS|America/Cayenne:SOCA,SOGS,SOOA,SOOG,SOOM,SOOS|America/Cayman:MWCB,MWCL,MWCR|America/Chicago:0WI8,2XS8,K11R,K1T7,K23M,K2F0,K2H0,K2I3,K3R9,K57C,KAAP,KABI,KABR,KACT,KADH,KADM,KADS,KAEX,KAFW,KAIZ,KALI,KALO,KAMA,KANB,KANE,KARA,KARV,KATW,KATY,KAUO,KAUS,KAUW,KBAD,KBBG,KBDE,KBEC,KBFM,KBHM,KBIS,KBIX,KBJI,KBKD,KBLV,KBMI,KBMQ,KBMT,KBNA,KBPT,KBRD,KBRL,KBRO,KBTR,KBUU,KBWG,KBYH,KCBM,KCDS,KCEW,KCFD,KCGI,KCGX,KCID,KCKC,KCKV,KCLL,KCMI,KCNW,KCOT,KCOU,KCRP,KCSM,KCUH,KCWA,KCWI,KCXO,KDAL,KDBQ,KDDC,KDEC,KDFW,KDHN,KDHT,KDLF,KDLH,KDLL,KDNV,KDPA,KDRI,KDRT,KDSM,KDTN,KDTO,KDTS,KDUC,KDVL,KDWH,KDYS,KEAU,KECP,KEDC,KEET,KEFD,KEFT,KEGT,KEGV,KEKY,KELD,KELO,KEMP,KEND,KENW,KEOK,KERV,KESF,KEUF,KEVV,KEWK,KF22,KFAR,KFCM,KFLD,KFLV,KFOD,KFOE,KFRI,KFSD,KFSI,KFSM,KFST,KFTW,KFYV,KGAD,KGBD,KGCK,KGFK,KGGG,KGKY,KGLH,KGLS,KGPT,KGPZ,KGRB,KGRI,KGRK,KGTR,KGTU,KGVT,KGWO,KGYY,KHBG,KHBR,KHDO,KHIB,KHLR,KHON,KHOP,KHOT,KHOU,KHQZ,KHRL,KHRO,KHRT,KHSV,KHUA,KHUT,KHYS,KIAB,KIAH,KICT,KIDL,KIGQ,KIKK,KIKV,KIMT,KINJ,KINK,KINL,KIOW,KIRK,KISN,KISW,KIWS,KIXD,KJAN,KJBR,KJEF,KJKA,KJLN,KJMS,KJOT,KJVL,KK83,KLAW,KLBB,KLBF,KLBL,KLBX,KLCH,KLFK,KLFT,KLIT,KLNK,KLNR,KLOT,KLRD,KLRF,KLSE,KLTS,KLWC,KMAF,KMCI,KMCK,KMCW,KMDQ,KMDW,KMEI,KMEM,KMFE,KMFI,KMGC,KMGM,KMHK,KMIB,KMIC,KMKC,KMKE,KMKL,KMKO,KMLC,KMLI,KMLU,KMNM,KMNZ,KMOB,KMOT,KMQY,KMSL,KMSN,KMSP,KMSY,KMWA,KMWC,KMWL,KMWM,KMXF,KNBG,KNDZ,KNEW,KNFW,KNGP,KNMM,KNPA,KNQA,KNQI,KNSE,KOFF,KOJC,KOKC,KOKM,KOLV,KOMA,KORD,KOSH,KOWB,KOZA,KPAH,KPAM,KPBF,KPBH,KPCZ,KPEQ,KPFN,KPIA,KPIB,KPIR,KPMB,KPNC,KPNM,KPNS,KPOE,KPOF,KPSX,KPWA,KPWK,KPYP,KRAC,KRBD,KRBM,KRDR,KRFD,KRHI,KRKP,KRKR,KRND,KRST,KRVS,KRYW,KSAT,KSBM,KSEM,KSEP,KSGF,KSGR,KSHV,KSIK,KSJT,KSKF,KSLN,KSPI,KSPS,KSPW,KSTC,KSTE,KSTJ,KSTL,KSTP,KSUS,KSUX,KSWO,KSZL,KTBN,KTCL,KTIK,KTKI,KTOP,KTPL,KTUL,KTUP,KTVF,KTXK,KTYR,KUGN,KUIN,KUOS,KUTA,KUVA,KVCT,KVOK,KVPS,KVYS,KWLD,KXNA,KY72,KYKN,XS46|America/Coral_Harbour:CYIB,CYPL,CYZS|America/Cordoba:SAAC,SAAG,SAAP,SAAR,SAAV,SACO,SANE,SANR,SAOC,SAOD,SAOM,SARC,SARE,SARF,SARI,SARL,SARM,SARP,SARS,SASQ,SATD,SATG,SATO,SATR,SATU|America/Costa_Rica:MRAN,MRAO,MRBA,MRBC,MRCA,MRCC,MRCH,MRCR,MRCV,MRDK,MREC,MRFI,MRGF,MRGP,MRGT,MRIA,MRLB,MRLC,MRLM,MRNS,MROC,MRPD,MRPJ,MRPM,MRPV,MRQP,MRSG,MRSR,MRST,MRSV,MRTR|America/Curacao:TNCB,TNCC,TNCE,TNCM,TNCS|America/Dawson_Creek:CYDQ,CYXJ|America/Denver:07MT,K4U9,K6S0,KA50,KABQ,KAIA,KAKO,KALM,KALS,KAPA,KASE,KBCE,KBDU,KBFF,KBIF,KBIL,KBJC,KBKF,KBMC,KBOI,KBTM,KBZN,KCDC,KCDR,KCEZ,KCNM,KCNY,KCOD,KCOS,KCPR,KCTB,KCVN,KCVS,KCYS,KDEN,KDIK,KDRO,KDTA,KEGE,KELP,KENV,KEVW,KFBR,KFCS,KFMN,KFNL,KGCC,KGDV,KGGW,KGJT,KGLD,KGNT,KGPI,KGTF,KGUC,KGUP,KHDN,KHIF,KHLN,KHMN,KHOB,KHVR,KIDA,KJAC,KLAA,KLAM,KLAR,KLGU,KLHX,KLND,KLRU,KLVM,KLVS,KLWT,KMLD,KMLS,KMSO,KMTJ,KMUO,KMYL,KOGD,KOLF,KONO,KPIH,KPUB,KPUC,KPVU,KRAP,KRCA,KRIF,KRIL,KRIW,KRKS,KROW,KRWL,KSAA,KSAF,KSBS,KSDY,KSGU,KSHR,KSLC,KSMN,KSNY,KSPF,KSRR,KSTK,KSUN,KTCC,KTCS,KTEX,KTWF,KVEL,KWRL,KWSD,KWYS,KZUN,UT25|America/Dominica:TDCF,TDPD|America/Edmonton:CEB3,CEM3,CFJ2,CYBB,CYBF,CYBW,CYCB,CYCO,CYCT,CYEG,CYET,CYEV,CYFR,CYFS,CYGE,CYGH,CYHI,CYHK,CYHY,CYKD,CYLL,CYMM,CYOA,CYOD,CYOJ,CYOP,CYPC,CYPE,CYPY,CYQF,CYQL,CYQU,CYRA,CYRM,CYSD,CYSM,CYSY,CYUB,CYVG,CYVQ,CYWJ,CYWY,CYXC,CYXD,CYXH,CYYC,CYYH,CYZF,CYZH,CYZU,CZFM,CZFN|America/El_Salvador:MSLP,MSSS|America/Fortaleza:SBAM,SBAR,SBCI,SBCV,SBFN,SBFZ,SBIL,SBIZ,SBJP,SBJU,SBKG,SBLE,SBLP,SBMO,SBMQ,SBMS,SBOI,SBPB,SBPJ,SBPL,SBPN,SBPS,SBQV,SBRF,SBSG,SBSL,SBSV,SBTC,SBTE,SBUF,SNBR,SNCL,SNCW,SNGI,SNIG,SNKV,SNMU,SNRU,SNVB,SWGI,SWGN|America/Godthab:BGAA,BGAM,BGAP,BGBW,BGCH,BGFH,BGGH,BGGN,BGJH,BGJN,BGMQ,BGNN,BGNS,BGSF,BGSS,BGUK,BGUM,BGUQ|America/Grand_Turk:MBGT,MBMC,MBNC,MBPV,MBSC,MBSY|America/Grenada:TGPY|America/Guadeloupe:TFFA,TFFB,TFFC,TFFM,TFFR,TFFS|America/Guatemala:MGBN,MGCB,MGGT,MGPB,MGQC,MGQZ,MGRT,MGSJ,MGTK|America/Guayaquil:SEAM,SECM,SECO,SECU,SEGU,SEGZ,SEIB,SEKK,SELJ,SELT,SEMA,SEMC,SEMH,SEMO,SEMT,SEMX,SEPS,SEPV,SEQE,SEQM,SERB,SERO,SESA,SESD,SESM,SETA,SETE,SETI,SETM,SETN,SETR,SETU|America/Guyana:PKSA,SYAN,SYAP,SYBT,SYCJ,SYGO,SYIB,SYKM,SYLD,SYLT,SYMB,SYMD,SYOR|America/Halifax:CCD4,CCE4,CCW3,CCZ2,CNH2,CYAW,CYCA,CYCH,CYCL,CYDP,CYFC,CYFT,CYHO,CYHZ,CYQI,CYQM,CYQY,CYSJ,CYSU,CYWK,CYYG,CYYR,CYZX,CZBF,CZUM|America/Havana:MUBA,MUBY,MUCA,MUCC,MUCF,MUCL,MUCM,MUCU,MUFL,MUGT,MUHA,MUHG,MUKW,MULM,MUMO,MUMZ,MUNG,MUOC,MUPB,MUPR,MUSA,MUSC,MUSL,MUSN,MUSS,MUTD,MUVR,MUVT|America/Hermosillo:MMCN,MMGM,MMHO,MMNG,MMPE|America/Jamaica:MKBS,MKJP,MKJS,MKKJ,MKNG,MKTP|America/Jujuy:SAOL,SASJ|America/La_Paz:SLBJ,SLCB,SLCC,SLCH,SLCO,SLCR,SLET,SLGY,SLLP,SLOR,SLPA,SLPO,SLPR,SLPS,SLRI,SLRQ,SLRY,SLSA,SLSB,SLSU,SLTJ,SLTR,SLUY,SLVM,SLVR,SLYA|America/Lima:SPAB,SPAS,SPAY,SPBC,SPBR,SPCH,SPCL,SPEO,SPEP,SPEQ,SPGM,SPHI,SPHO,SPHY,SPHZ,SPIM,SPJI,SPJJ,SPJL,SPJR,SPLO,SPLP,SPME,SPMS,SPNC,SPOL,SPPY,SPQT,SPQU,SPRM,SPRU,SPSO,SPST,SPTN,SPTU,SPUR,SPYL,SPZA,SPZO|America/Los_Angeles:66CA,K62S,KACV,KALW,KAPC,KAST,KAVX,KBAB,KBDN,KBFI,KBFL,KBLH,KBLI,KBNO,KBUR,KBYS,KCCR,KCEC,KCIC,KCLM,KCLS,KCOE,KCRQ,KCVO,KCXL,KDLS,KDVO,KDWA,KEAT,KEDW,KEKO,KELY,KEUG,KF70,KFAT,KFHR,KFUL,KGEG,KGRF,KHHR,KHIO,KHND,KHQM,KHWD,KINS,KIPL,KIYK,KKLS,KLAS,KLAX,KLGB,KLHM,KLKV,KLMT,KLPC,KLSV,KLVK,KLWS,KM94,KMAE,KMCC,KMCE,KMER,KMFR,KMHR,KMHV,KMMH,KMMV,KMOD,KMPI,KMRY,KMWH,KMYV,KNFL,KNGZ,KNID,KNJK,KNKX,KNLC,KNOW,KNSI,KNTD,KNUC,KNUQ,KNUW,KNXP,KNZJ,KNZY,KOAK,KOAR,KOKB,KOLM,KONP,KONT,KORS,KOTH,KOXR,KPAE,KPAO,KPDT,KPDX,KPMD,KPOC,KPSC,KPSP,KPUW,KPWT,KRAL,KRBL,KRDD,KRDM,KREI,KRIR,KRIU,KRIV,KRNM,KRNO,KRNT,KS39,KS40,KSAC,KSAN,KSBA,KSBD,KSBP,KSCK,KSDM,K" +
        "SEA,KSEE,KSFF,KSFO,KSHN,KSJC,KSKA,KSLE,KSLI,KSMF,KSMO,KSMX,KSNA,KSPB,KSPZ,KSQL,KSTS,KSUU,KTCM,KTIW,KTMK,KTNX,KTOA,KTRK,KTRM,KTTD,KTVL,KUDD,KVBG,KVCV,KVGT,KVIS,KVNY,KWHP,KYKM,OG39,WA19,WA77|America/Managua:MNBL,MNBR,MNBZ,MNCI,MNLN,MNMG,MNPC,MNRT,MNSC,MNSI,MNWP|America/Martinique:TFFF|America/Mazatlan:MM52,MMCG,MMCL,MMCS,MMCU,MMDA,MMEP,MMLM,MMLP,MMLT,MMMZ,MMSD,MMSL|America/Mendoza:SAME,SAMM,SAMR|America/Mexico_City:MMAA,MMAN,MMAS,MMBT,MMCB,MMCC,MMCE,MMCH,MMCP,MMCT,MMCV,MMCY,MMDO,MMGL,MMHC,MMIA,MMIO,MMIT,MMJA,MMLC,MMLO,MMMA,MMMD,MMMM,MMMT,MMMV,MMMX,MMMY,MMNL,MMOX,MMPA,MMPB,MMPC,MMPG,MMPN,MMPR,MMPS,MMQT,MMRX,MMSC,MMSP,MMTA,MMTB,MMTC,MMTG,MMTM,MMTN,MMTO,MMTP,MMVA,MMVR,MMZC,MMZH,MMZM,MMZO,MMZP|America/Miquelon:LFVM,LFVP|America/Montevideo:SUAA,SUCA,SUDU,SULS,SUMU,SUPE,SURV,SUSO|America/Montserrat:TRPG|America/Nassau:MYAB,MYAF,MYAK,MYAM,MYAN,MYAP,MYAS,MYAT,MYBC,MYBG,MYBS,MYCA,MYCB,MYCI,MYEB,MYEF,MYEG,MYEH,MYEM,MYEN,MYER,MYES,MYGF,MYIG,MYLD,MYLS,MYMM,MYNN,MYPI,MYRD,MYRP,MYSM|America/New_York:07FA,20GA,7FA1,7FL4,FA08,FA54,GA04,K0V4,K2A5,K4A7,K52A,K5B2,K6D9,K6J4,K7W6,KAAF,KABE,KABY,KACJ,KACK,KACY,KADW,KAGC,KAGS,KAHN,KAIK,KAJR,KAKR,KALB,KAND,KANP,KANQ,KAOH,KAOO,KAPF,KAPG,KAPN,KARB,KART,KARW,KASH,KASW,KATL,KAUG,KAVL,KAVO,KAVP,KAZO,KBAF,KBCT,KBDL,KBDR,KBED,KBFD,KBGE,KBGM,KBGR,KBHB,KBID,KBIV,KBKL,KBKW,KBLF,KBMG,KBOS,KBOW,KBQK,KBTV,KBUF,KBUY,KBVI,KBVY,KBWI,KCAE,KCAK,KCAR,KCBE,KCCO,KCDN,KCDW,KCEF,KCEU,KCGC,KCGF,KCHA,KCHN,KCHO,KCHS,KCIU,KCKB,KCKF,KCLE,KCLT,KCLW,KCMH,KCMX,KCOF,KCON,KCQW,KCRE,KCRW,KCSG,KCTJ,KCTY,KCVG,KCVX,KCXY,KCZG,KCZL,KDAB,KDAN,KDAW,KDAY,KDBN,KDCA,KDED,KDET,KDKK,KDKX,KDNL,KDNN,KDOV,KDQH,KDRM,KDTW,KDUJ,KDXR,KDYL,KECG,KEEN,KEKN,KELM,KEPM,KERI,KERY,KESC,KESN,KEWB,KEWN,KEWR,KEYW,KFAF,KFAY,KFBG,KFDW,KFDY,KFFA,KFFC,KFFO,KFFT,KFIT,KFKL,KFLL,KFLO,KFME,KFMH,KFMY,KFNT,KFOK,KFPR,KFRG,KFTK,KFTY,KFVE,KFWA,KFXE,KFZG,KFZI,KGAI,KGDW,KGED,KGEO,KGFL,KGGE,KGHG,KGIF,KGNV,KGON,KGQQ,KGRR,KGSB,KGSO,KGSP,KGTB,KGUS,KGVL,KGVQ,KHAO,KHDI,KHEF,KHFD,KHGR,KHKY,KHLG,KHMZ,KHPN,KHQU,KHST,KHTL,KHTS,KHUF,KHUL,KHVN,KHWO,KHXD,KHYA,KHYW,KHZL,KIAD,KIAG,KIJD,KILG,KILM,KILN,KIMM,KIND,KINT,KIPT,KISM,KISO,KISP,KITH,KIZG,KJAX,KJES,KJFK,KJHW,KJQF,KJRA,KJRB,KJST,KJXN,KJYL,KJYO,KJZI,KJZP,KLAF,KLAL,KLAN,KLBE,KLBT,KLCK,KLCQ,KLDJ,KLEB,KLEW,KLEX,KLFI,KLGA,KLGC,KLHV,KLHW,KLKP,KLNA,KLNN,KLNS,KLOM,KLOU,KLOZ,KLPR,KLRO,KLSF,KLUK,KLWA,KLWB,KLWM,KLYH,KLZU,KMBL,KMBS,KMCF,KMCN,KMCO,KMDT,KMFD,KMGE,KMGJ,KMGW,KMGY,KMHT,KMIA,KMIE,KMIV,KMKG,KMKY,KMLB,KMLJ,KMLT,KMMI,KMMU,KMPV,KMQI,KMQS,KMQT,KMRB,KMRN,KMSS,KMTC,KMTH,KMTN,KMUI,KMVL,KMVY,KMYR,KNCA,KNEL,KNGU,KNHK,KNIP,KNKT,KNQX,KNTU,KNXX,KNYG,KOAJ,KOBE,KOCF,KOCW,KOEB,KOGS,KOMN,KOPF,KOQN,KOQU,KORF,KORH,KORL,KOSC,KOSU,KOWD,KOXC,KPBG,KPBI,KPBX,KPCW,KPDK,KPGD,KPGV,KPHD,KPHF,KPHK,KPHL,KPHN,KPIE,KPIM,KPIT,KPJC,KPKB,KPLN,KPMP,KPNE,KPOB,KPQI,KPSM,KPTB,KPTK,KPVC,KPVD,KPWM,KPYM,KRCZ,KRDG,KRDU,KRIC,KRID,KRKD,KRME,KRMG,KRMY,KROA,KROC,KRSW,KRUT,KRWI,KRYY,KSAV,KSAW,KSBN,KSBO,KSBY,KSCH,KSDC,KSDF,KSEF,KSFB,KSFZ,KSGH,KSGJ,KSHD,KSKY,KSLK,KSMD,KSME,KSMQ,KSOP,KSPG,KSRQ,KSSC,KSSI,KSUA,KSVH,KSVN,KSWF,KSYR,KTAN,KTEB,KTIX,KTLH,KTMA,KTMB,KTNT,KTOC,KTOL,KTPA,KTRI,KTTN,KTTS,KTVC,KTVI,KTYS,KUDG,KUKF,KUMP,KUNI,KUNV,KUZA,KVAD,KVAY,KVLD,KVNC,KVNW,KVPC,KVQQ,KVRB,KVVS,KW63,KWAL,KWBW,KWDR,KWRB,KWRI,KWST,KWWD,KXFL,KYIP,KYNG,KZPH,NK39,NY94|America/Panama:MPBO,MPCE,MPCH,MPDA,MPEJ,MPHO,MPJE,MPLP,MPMG,MPOA,MPSA,MPTO|America/Paramaribo:SMAF,SMBN,SMCO,SMDA,SMDU,SMJP,SMKA,SMKE,SMLA,SMMO,SMNI,SMPA,SMPT,SMSI,SMSK,SMSM,SMST,SMWA,SMWS,SMZO|America/Phoenix:18AZ,1AZ0,KA39,KAVQ,KBXK,KCGZ,KCHD,KDGL,KDMA,KDUG,KDVT,KE25,KE63,KFFZ,KFHU,KFLG,KGCN,KGEU,KGYR,KHII,KINW,KIWA,KLUF,KMZJ,KNYL,KOLS,KP08,KP52,KPGA,KPHX,KPRC,KSAD,KSDL,KSEZ,KSOW,KTUS|America/Port-au-Prince:MTCA,MTCH,MTJA,MTJE,MTPP,MTPX|America/Port_of_Spain:TTCP,TTPP|America/Puerto_Rico:TJAB,TJBQ,TJCG,TJCP,TJFA,TJIG,TJMZ,TJPS,TJRV,TJSJ|America/Regina:CYBE,CYEN,CYHB,CYKY,CYLJ,CYMJ,CYNL,CYPA,CYQR,CYQV,CYQW,CYSF,CYVC,CYVT,CYXE,CYYN,CZFD,CZWL|America/Rio_Branco:SBCZ,SBRB,SBTK|America/Santiago:SCAR,SCBA,SCBQ,SCCC,SCCF,SCCH,SCCI,SCCL,SCCY,SCDA,SCEL,SCES,SCFA,SCFM,SCFT,SCFX,SCGE,SCGZ,SCHA,SCIC,SCIE,SCIR,SCJO,SCLL,SCNT,SCPC,SCPE,SCPQ,SCRG,SCRT,SCSE,SCTB,SCTC,SCTE,SCTN,SCVD,SCVM|America/Santo_Domingo:MDAB,MDBH,MDCR,MDCY,MDCZ,MDHE,MDJB,MDLR,MDPC,MDPP,MDSD,MDSI,MDST|America/Sao_Paulo:SBAF,SBAN,SBAQ,SBAU,SBAX,SBBG,SBBH,SBBI,SBBP,SBBQ,SBBR,SBBU,SBCA,SBCB,SBCD,SBCF,SBCH,SBCM,SBCN,SBCO,SBCP,SBCT,SBCX,SBDN,SBES,SBFI,SBFL,SBFU,SBGL,SBGO,SBGP,SBGR,SBGU,SBGV,SBGW,SBIP,SBIT,SBJF,SBJV,SBKP,SBLJ,SBLN,SBLO,SBLS,SBMC,SBME,SBMG,SBMK,SBML,SBMT,SBNF,SBNM,SBPA,SBPC,SBPF,SBPK,SBRJ,SBRP,SBSC,SBSJ,SBSM,SBSP,SBSR,SBST,SBTD,SBTL,SBUG,SBUL,SBUR,SBVG,SBVT,SBYS,SDAI,SDAM,SDBK,SDCO,SDNS,SDNY,SDSC,SDZY,SIMK,SJTC,SNDT,SNPD,SSBL,SSCK,SSER,SSFB,SSJA,SSUM,SSZR,SWLC|America/Scoresbysund:BGCO,BGSC|America/St_Johns:CCA6,CCK4,CCP4,CYAY,CYDF,CYJT,CYMH,CYQX,CYYT|America/St_Kitts:TKPK,TKPN|America/St_Lucia:TLPC,TLPL|America/St_Thomas:TIST,TISX,VI22|America/St_Vincent:TVSA,TVSB,TVSC,TVSM,TVSU|America/Tegucigalpa:MHAH,MHBL,MHLC,MHLM,MHNJ,MHPL,MHRO,MHTE,MHTG,MHTJ,MHUT|America/Thule:BGQQ,BGTL|America/Tijuana:MMES,MMGR,MMML,MMSF,MMTJ|America/Toronto:CJV7,CKL3,CLA4,CNC3,CND4,CNF4,CNJ4,CNK4,CNM5,CNT3,CNU8,CNV8,CNY3,CSU2,CYAM,CYAQ,CYAS,CYAT,CYBC,CYBG,CYCC,CYCN,CYCY,CYEE,CYEL,CYEM,CYER,CYFA,CYFB,CYFD,CYFE,CYFH,CYFJ,CYGK,CYGL,CYGP,CYGQ,CYGR,CYGT,CYGV,CYGW,CYGZ,CYHA,CYHF,CYHH,CYHM,CYHN,CYHS,CYHU,CYIK,CYIO,CYJN,CYKF,CYKG,CYKL,CYKO,CYKQ,CYKX,CYKZ,CYLA,CYLC,CYLD,CYLH,CYLS,CYLT,CYLU,CYMG,CYMO,CYMT,CYMU,CYMW,CYMX,CYNA,CYNC,CYND,CYNM,CYOO,CYOW,CYPH,CYPN,CYPO,CYPQ,CYPX,CYQA,CYQB,CYQG,CYQN,CYQT,CYRI,CYRJ,CYRQ,CYSB,CYSC,CYSG,CYSN,CYSP,CYSR,CYTA,CYTE,CYTF,CYTQ,CYTR,CYTS,CYTZ,CYUL,CYUX,CYUY,CYVB,CYVM,CYVO,CYVP,CYVV,CYWA,CYWP,CYXK,CYXP,CYXR,CYXU,CYXZ,CYYB,CYYU,CYYW,CYYY,CYYZ,CYZD,CYZE,CYZG,CYZR,CYZV,CZBA,CZBM,CZEM,CZKE|America/Tortola:TUPJ,TUPW|America/Vancouver:CAB3,CAC8,CAD4,CAE5,CAJ4,CAP5,CAQ3,CAV3,CAX6,CBW4,CYAZ,CYBD,CYBL,CYCD,CYCG,CYCW,CYDA,CYDB,CYDC,CYDL,CYGB,CYHC,CYJM,CYJQ,CYKA,CYLW,CYMA,CYNJ,CYOC,CYPK,CYPR,CYPW,CYQH,CYQQ,CYQZ,CYRV,CYVR,CYWH,CYWL,CYXS,CYXT,CYXX,CYXY,C" +
        "YYD,CYYE,CYYF,CYYJ,CYZP,CYZT,CYZW,CYZY,CZBB,CZFA,CZML,CZMT,CZSW|America/Winnipeg:CJT2,CJX7,CKB6,CKD9,CKQ3,CNE3,CPV7,CPV8,CYAC,CYAG,CYAV,CYAX,CYBK,CYBQ,CYBR,CYBT,CYBV,CYCR,CYCS,CYDN,CYEK,CYEU,CYFO,CYGM,CYGO,CYGX,CYHD,CYIV,CYNE,CYOH,CYPG,CYPM,CYQD,CYQK,CYRB,CYRL,CYRS,CYRT,CYST,CYTH,CYTL,CYUT,CYVZ,CYWG,CYXL,CYXN,CYYL,CYYQ,CZAC,CZBD,CZGI,CZGR,CZJN,CZMD,CZPB,CZRJ,CZSJ,CZSN,CZTM,CZWH|Antarctica/South_Pole:EGAR,NZIR,NZPG,NZSP,NZWD,SAWB,SCRM,YWKS|Arctic/Longyearbyen:ENAS,ENJA,ENSA,ENSB|Asia/Aden:OYAA,OYAT,OYBA,OYBN,OYGD,OYHD,OYRN,OYSN,OYSQ,OYSY,OYTZ|Asia/Amman:OJAI,OJAM,OJAQ,OJHF,OJMF|Asia/Anadyr:UHMA,UHMD,UHMI,UHML,UHMO,UHPK,UHPO,UHPP|Asia/Ashgabat:UTAA,UTAK,UTAM,UTAT,UTAV|Asia/Baghdad:ORAA,ORAT,ORBD,ORBI,ORBM,ORER,ORKK,ORMM,ORNI,ORSU|Asia/Bahrain:OBBI,OBBS|Asia/Baku:UB13,UBBB,UBBG,UBBL,UBBN,UBBQ,UBBY|Asia/Bangkok:VTBD,VTBK,VTBL,VTBO,VTBS,VTBU,VTBW,VTCC,VTCH,VTCI,VTCL,VTCN,VTCP,VTCT,VTPB,VTPH,VTPI,VTPL,VTPM,VTPN,VTPO,VTPP,VTPT,VTPY,VTSA,VTSB,VTSC,VTSE,VTSF,VTSG,VTSH,VTSK,VTSM,VTSN,VTSP,VTSR,VTSS,VTST,VTUD,VTUI,VTUJ,VTUK,VTUL,VTUN,VTUO,VTUQ,VTUR,VTUU,VTUV,VTUW|Asia/Beirut:OLBA,OLKA|Asia/Bishkek:UA30,UAAT,UAFM,UAFO|Asia/Brunei:WBAK,WBSB|Asia/Calcutta:VA1P,VAAH,VAAK,VAAU,VABB,VABI,VABJ,VABM,VABO,VABP,VABV,VADN,VADS,VAGN,VAGO,VAHB,VAID,VAJB,VAJM,VAKE,VAKJ,VAKP,VAKS,VAND,VANP,VAOZ,VAPO,VAPR,VARK,VARP,VASL,VASU,VAUD,VEAN,VEAT,VEBD,VEBI,VEBK,VEBS,VECC,VECO,VEDB,VEGK,VEGT,VEGY,VEHK,VEIM,VEJH,VEJS,VEJT,VEKR,VEKU,VELP,VELR,VEMN,VEMR,VEMZ,VENP,VEPH,VEPT,VEPU,VERC,VERK,VETZ,VEUK,VEVZ,VEZO,VI73,VIAG,VIAL,VIAR,VIBK,VIBL,VIBN,VIBR,VIBT,VIBW,VIBY,VICG,VICX,VIDD,VIDN,VIDP,VIGG,VIGR,VIHR,VIJN,VIJO,VIJP,VIJR,VIJU,VIKA,VIKO,VILD,VILH,VILK,VIPK,VIPL,VIPT,VIRB,VISM,VISP,VISR,VIST,VOAT,VOBI,VOBL,VOBR,VOBZ,VOCB,VOCI,VOCL,VOCP,VOCX,VODG,VOHY,VOMD,VOML,VOMM,VOMY,VONS,VOPB,VOPC,VORY,VOSM,VOTJ,VOTP,VOTR,VOTV,VOTX,VOYK|Asia/Colombo:VCBI,VCCA,VCCB,VCCC,VCCG,VCCJ,VCCK,VCCS,VCCT,VCCW,VCRI|Asia/Damascus:OSAP,OSDI,OSDZ,OSKL,OSLK,OSPR|Asia/Dhaka:VGBR,VGCB,VGEG,VGIS,VGJR,VGRJ,VGSD,VGSY,VGTJ,VGZR|Asia/Dili:WPDB,WPDL,WPEC|Asia/Dubai:OMAA,OMAD,OMAH,OMAJ,OMAL,OMAM,OMAR,OMAS,OMAZ,OMBY,OMDB,OMDM,OMDW,OMFJ,OMRK,OMSJ|Asia/Dushanbe:UTDD,UTDK,UTDL,UTDT|Asia/Gaza:LVGZ|Asia/Hong_Kong:VHHH,VHSK,VHST|Asia/Hovd:ZMKD,ZMUG,ZMUL|Asia/Irkutsk:UIBB,UIBS,UIIB,UIII,UIIR,UIKB,UIKE,UIKK,UITT,UIUB,UIUN,UIUU|Asia/Jakarta:WAOI,WAOM,WAOP,WAOS,WARA,WARI,WARJ,WARQ,WARR,WARS,WI1A,WIAT,WIBB,WIBD,WICB,WICC,WICD,WICM,WIDD,WIDN,WIDS,WIHH,WIHL,WIHP,WIII,WIMB,WIME,WIMG,WIMK,WIMM,WIMN,WIMS,WIOD,WIOG,WIOK,WIOM,WION,WIOO,WIOP,WIOS,WIPA,WIPK,WIPL,WIPP,WIPQ,WIPR,WIPT,WITB,WITG,WITL,WITM,WITT|Asia/Jayapura:WABB,WABI,WABP,WAJB,WAJJ,WAJM,WAJR,WAJS,WAJW,WAKK,WAMR,WAMT,WAPL,WAPP,WASB,WASF,WASK,WASO,WASR,WASW,WAXX|Asia/Jerusalem:LLBG,LLBS,LLEK,LLES,LLET,LLEY,LLHA,LLHS,LLIB,LLMG,LLMZ,LLNV,LLOV,LLRD,LLRM,LLSD,OJJR|Asia/Kabul:OABN,OABT,OACC,OAFZ,OAHR,OAIX,OAJL,OAKB,OAKN,OAKS,OAMN,OAMS,OASA,OASD,OASG,OASH,OATN,OAUZ,OAZI,OAZJ|Asia/Karachi:OPBG,OPBN,OPBW,OPCH,OPDB,OPDG,OPDI,OPFA,OPGD,OPGT,OPJA,OPJI,OPKC,OPKD,OPKH,OPLA,OPLH,OPMA,OPMF,OPMI,OPMJ,OPMR,OPMT,OPNH,OPOK,OPOR,OPPC,OPPG,OPPI,OPPS,OPQS,OPQT,OPRK,OPRN,OPRS,OPRT,OPSD,OPSK,OPSN,OPSS,OPST,OPSU,OPTH,OPTU,OPWN,OPZB|Asia/Katmandu:VNBG,VNBJ,VNBP,VNBR,VNBW,VNCG,VNDG,VNDH,VNDP,VNJL,VNJP,VNJS,VNKL,VNKT,VNLD,VNLK,VNMA,VNMG,VNNG,VNPK,VNPL,VNRC,VNRK,VNRT,VNSB,VNSI,VNSK,VNST,VNTJ,VNTR,VNVT|Asia/Krasnoyarsk:UNAA,UNBB,UNBG,UNBI,UNCC,UNEE,UNIB,UNII,UNIP,UNIT,UNIW,UNKI,UNKL,UNKM,UNKY,UNLL,UNNE,UNNT,UNSS,UNTT,UNWW,UODD,UOHH,UOII,UOOO,UOTT|Asia/Kuala_Lumpur:WBGB,WBGC,WBGF,WBGG,WBGI,WBGJ,WBGK,WBGL,WBGM,WBGQ,WBGR,WBGS,WBGW,WBGZ,WBKD,WBKK,WBKL,WBKM,WBKS,WBKT,WBKW,WBMU,WMAP,WMBT,WMKA,WMKB,WMKC,WMKD,WMKE,WMKF,WMKI,WMKJ,WMKK,WMKL,WMKM,WMKN,WMKP,WMPA,WMPR,WMSA|Asia/Kuwait:OKAS,OKBK|Asia/Macau:VMMC|Asia/Makassar:WA44,WAAA,WADA,WADB,WADD,WADL,WADS,WADT,WADW,WALG,WALJ,WALK,WALL,WALR,WALS,WALT,WAMG,WAMH,WAML,WAMM,WAMP,WAMW,WAOC,WAON,WAOO,WATC,WATE,WATG,WATM,WATO,WATT,WAWM,WAWS,WAWT,WAWW,WRLB,WRLF,WRLP|Asia/Manila:RPLB,RPLC,RPLI,RPLL,RPLO,RPLP,RPLU,RPMB,RPMC,RPMD,RPME,RPMG,RPMH,RPMJ,RPML,RPMN,RPMO,RPMP,RPMR,RPMS,RPMW,RPMZ,RPNS,RPSD,RPUB,RPUD,RPUF,RPUG,RPUH,RPUL,RPUM,RPUN,RPUQ,RPUR,RPUS,RPUT,RPUV,RPUW,RPUY,RPUZ,RPVA,RPVB,RPVC,RPVD,RPVE,RPVF,RPVG,RPVI,RPVJ,RPVK,RPVM,RPVO,RPVP,RPVR,RPVS,RPVT,RPVU,RPVV,RPVW|Asia/Muscat:OOKB,OOMA,OOMS,OOSA,OOTH|Asia/Nicosia:LCEN,LCLK,LCPH|Asia/Omsk:UNOO|Asia/Oral:UARR,UATE,UATG,UATT|Asia/Phnom_Penh:VDBG,VDKH,VDKT,VDPP,VDRK,VDSR,VDST,VDSV|Asia/Pyongyang:ZKHM,ZKPY,ZKSD|Asia/Qatar:OTBD,OTBH|Asia/Qyzylorda:UAAA,UAAH,UACC,UACK,UACP,UADD,UAII,UAKD,UAKK,UAOL,UAOO,UASB,UASK,UASP,UASS,UAUR,UAUU|Asia/Rangoon:VYAN,VYAS,VYBG,VYBM,VYBP,VYDW,VYEL,VYHH,VYHL,VYKG,VYKI,VYKL,VYKP,VYKT,VYLK,VYLS,VYLY,VYMD,VYME,VYMK,VYMM,VYMO,VYMS,VYMW,VYMY,VYNP,VYNS,VYNT,VYPA,VYPN,VYPT,VYPU,VYPY,VYST,VYSW,VYTD,VYTL,VYTO,VYXG,VYYE,VYYY|Asia/Riyadh:OEAB,OEAH,OEAO,OEBA,OEBH,OEBQ,OEDF,OEDR,OEDW,OEGN,OEGS,OEGT,OEHL,OEJB,OEJF,OEJN,OEKK,OEMA,OENG,OEPA,OEPC,OEPF,OEPJ,OEPS,OERB,OERF,OERK,OERM,OERR,OERT,OESB,OESH,OESK,OESL,OETB,OETF,OETH,OETN,OETR,OEWD,OEWJ,OEYN|Asia/Saigon:VVBM,VVCA,VVCI,VVCM,VVCR,VVCS,VVCT,VVDB,VVDH,VVDL,VVDN,VVGL,VVKP,VVNB,VVNS,VVNT,VVPB,VVPC,VVPK,VVPQ,VVPR,VVRG,VVTH,VVTS,VVVH|Asia/Samarkand:UTKA,UTKF,UTKN,UTNN,UTNU,UTSA,UTSB,UTSL,UTSN,UTSS,UTST,UTTT|Asia/Seoul:RKJB,RKJJ,RKJK,RKJM,RKJU,RKJY,RKND,RKNN,RKNW,RKNY,RKPC,RKPD,RKPE,RKPK,RKPS,RKPU,RKSG,RKSI,RKSM,RKSO,RKSS,RKSW,RKTH,RKTN,RKTU,RKTY|Asia/Shanghai:ZBAA,ZBCF,ZBCZ,ZBDH,ZBDS,ZBDT,ZBHD,ZBHH,ZBLA,ZBLL,ZBMZ,ZBNY,ZBOW,ZBSH,ZBSJ,ZBTJ,ZBTL,ZBUH,ZBUL,ZBXH,ZBYC,ZBYN,ZBYZ,ZGBH,ZGBS,ZGCD,ZGCJ,ZGDY,ZGFS,ZGGG,ZGHA,ZGHZ,ZGKL,ZGLG,ZGMX,ZGNN,ZGOW,ZGSD,ZGSZ,ZGWZ,ZGZH,ZGZJ,ZHCC,ZHES,ZHHH,ZHLY,ZHNY,ZHXF,ZHYC,ZJHK,ZJSY,ZLAK,ZLAN,ZLDH,ZLGM,ZLGY,ZLHZ,ZLIC,ZLJN,ZLJQ,ZLLL,ZLQY,ZLSN,ZLTS,ZLXH,ZLXN,ZLXY,ZLYA,ZLYL,ZLZW,ZLZY,ZPBS,ZPDL,ZPDQ,ZPJH,ZPLC,ZPLJ,ZPLX,ZPPP,ZPSM,ZPZT,ZSAM,ZSAQ,ZSCG,ZSCN,ZSDY,ZSFY,ZSFZ,ZSGZ,ZSHC,ZSJA,ZSJD,ZSJH,ZSJJ,ZSJN,ZSJU,ZSLD,ZSLG,ZSLQ,ZSLY,ZSNB,ZSNJ,ZSOF,ZSPD,ZSQD,ZSQZ,ZSSH,ZSSS,ZSSZ,ZSTX,ZSWF,ZSWH,ZSWX,ZSWY,ZSWZ,ZSXZ,ZSYA,ZSYC,ZSYN,ZSYT,ZSYW,ZSZS,ZUAL,ZUAS,ZUBD,ZUBJ,ZUCK,ZUDC,ZUDX,ZUGU,ZUGY,ZUJZ,ZUKD,Z" +
        "ULS,ZULZ,ZUMY,ZUNC,ZUNP,ZUNZ,ZUQJ,ZURK,ZUTC,ZUTR,ZUUU,ZUWX,ZUXC,ZUYB,ZUYI,ZUZH,ZUZY,ZWAK,ZWAT,ZWCM,ZWHM,ZWKC,ZWKL,ZWKM,ZWKN,ZWNL,ZWSH,ZWTC,ZWTN,ZWTP,ZWWW,ZWYN,ZYAS,ZYBS,ZYCC,ZYCH,ZYCY,ZYDD,ZYDQ,ZYHB,ZYHE,ZYJD,ZYJM,ZYJX,ZYJZ,ZYLD,ZYLS,ZYMD,ZYMH,ZYQQ,ZYTL,ZYTN,ZYTX,ZYYJ|Asia/Singapore:WSAG,WSAP,WSAT,WSSL,WSSS|Asia/Srednekolymsk:UEMA,UESK,UESO,UESS,UESU,UHMH,UHMM,UHMS,UHMW,UHSS|Asia/Taipei:RCBS,RCCM,RCDC,RCDI,RCFG,RCFN,RCGI,RCGM,RCKH,RCKU,RCKW,RCLG,RCLY,RCMQ,RCMT,RCNN,RCPO,RCQC,RCQS,RCSQ,RCSS,RCTP,RCWA,RCYU|Asia/Tbilisi:UGKO,UGSB,UGSS,UGTB|Asia/Tehran:OIAA,OIAD,OIAG,OIAH,OIAI,OIAJ,OIAM,OIAW,OIBA,OIBB,OIBH,OIBI,OIBK,OIBL,OIBP,OIBQ,OIBS,OIBV,OICC,OICI,OICK,OICS,OIFE,OIFH,OIFK,OIFM,OIFP,OIFS,OIGG,OIHH,OIHR,OIIA,OIIC,OIID,OIIE,OIIG,OIII,OIIK,OIIM,OIKB,OIKJ,OIKK,OIKM,OIKP,OIKQ,OIKR,OIKY,OIMB,OIMC,OIMJ,OIMM,OIMN,OIMS,OIMT,OINE,OING,OINN,OINR,OINZ,OISF,OISJ,OISL,OISR,OISS,OISY,OITK,OITL,OITM,OITP,OITR,OITT,OITZ,OIYY,OIZB,OIZC,OIZH,OIZI,OIZS|Asia/Thimphu:VQPR|Asia/Tokyo:RJAA,RJAF,RJAH,RJAM,RJAN,RJAW,RJBB,RJBD,RJBE,RJBH,RJBK,RJBT,RJCB,RJCC,RJCH,RJCJ,RJCK,RJCM,RJCN,RJCO,RJCT,RJCW,RJDA,RJDB,RJDC,RJDT,RJEB,RJEC,RJEO,RJER,RJFA,RJFC,RJFE,RJFF,RJFG,RJFK,RJFM,RJFN,RJFO,RJFR,RJFS,RJFT,RJFU,RJFY,RJFZ,RJGG,RJKA,RJKB,RJKI,RJKN,RJNA,RJNF,RJNG,RJNH,RJNK,RJNO,RJNT,RJNW,RJNY,RJOA,RJOB,RJOC,RJOE,RJOF,RJOH,RJOK,RJOM,RJOO,RJOR,RJOS,RJOT,RJOW,RJOY,RJOZ,RJSA,RJSC,RJSD,RJSF,RJSH,RJSI,RJSK,RJSM,RJSN,RJSR,RJSS,RJST,RJSY,RJTA,RJTE,RJTH,RJTJ,RJTK,RJTL,RJTO,RJTQ,RJTR,RJTT,RJTY,ROAH,RODE,RODN,ROIG,ROKJ,ROKR,ROMD,ROMY,RORA,RORK,RORS,RORT,RORY,ROTM,ROYN|Asia/Ulaanbaatar:ZMAH,ZMAT,ZMBH,ZMBN,ZMCD,ZMDN,ZMDZ,ZMMN,ZMUB|Asia/Vientiane:VLHS,VLLB,VLLN,VLOS,VLPS,VLPV,VLSK,VLSN,VLSV,VLVT,VLXK|Asia/Vladivostok:UEBB,UEMT,UHHH,UHHT,UHKD,UHKK,UHOO,UHWK,UHWW|Asia/Yakutsk:UEEA,UEEE,UELL,UEMH,UEMM,UEMO,UEMU,UENS,UERA,UERL,UERO,UERP,UERR,UERS,UERT,UEST,UHBB,UIAA,UIAR|Asia/Yekaterinburg:USCC,USCM,USDD,USHB,USHH,USHN,USHS,USHU,USHY,USMM,USMU,USNN,USNR,USPP,USRK,USRN,USRO,USRR,USSK,USSS,USTR,USUU,UWOD,UWOH,UWOO,UWOR,UWUU|Asia/Yerevan:UDLS,UDSG,UDYE,UDYZ|Atlantic/Azores:LPAZ,LPCR,LPFL,LPGR,LPHR,LPLA,LPPD,LPPI,LPSJ|Atlantic/Bermuda:TXKF|Atlantic/Canary:GCFV,GCGM,GCHI,GCLA,GCLP,GCRR,GCTS,GCXO|Atlantic/Cape_Verde:GVAC,GVBA,GVMA,GVNP,GVSF,GVSN,GVSV|Atlantic/Faeroe:EKMS,EKVG|Atlantic/Reykjavik:BIAR,BIBA,BIBD,BIEG,BIGJ,BIGR,BIHN,BIHU,BIIS,BIKF,BIKR,BINF,BIPA,BIRK,BIRL,BISF,BISI,BITN,BIVM,BIVO|Atlantic/St_Helena:FHAW|Atlantic/Stanley:EGYP,SFAL|Australia/Adelaide:YBEE,YBHI,YCBP,YCDU,YKSC,YLEC,YMTG,YOLD,YOOM,YPAD,YPAG,YPED,YPLC,YPMH,YPPF,YPSH,YPWR,YREN,YWHA,YYTA|Australia/Brisbane:YAMB,YAUR,YBAF,YBAM,YBAR,YBAU,YBBN,YBCG,YBCK,YBCS,YBCV,YBDV,YBHM,YBIE,YBKT,YBMA,YBMC,YBMK,YBOI,YBOK,YBOU,YBPI,YBPN,YBRK,YBTL,YBTR,YBUD,YBWP,YBWW,YCCA,YCCT,YCCY,YCKN,YCMU,YCOE,YDKI,YDMG,YDNI,YEML,YGAT,YGAY,YGKL,YGLA,YHBA,YHID,YHUG,YHYN,YIFL,YJLC,YKMB,YKOW,YKUB,YLHR,YLLE,YLRE,YLZI,YMAA,YMRB,YMRT,YMTI,YMUI,YMYB,YNTN,YPAM,YPMP,YQLP,YRED,YROM,YSGE,YSHR,YSII,YTDR,YTGM,YTNG,YTWB,YWBS,YWDH,YWHI,YWTN,YYKI,YYMI|Australia/Darwin:YAYE,YBAS,YBTI,YCOO,YELD,YGTE,YHOO,YJAB,YKKG,YLEV,YMGB,YMGD,YMHU,YPDN,YPGV,YPTN,YRNG,YRRB,YTNK,YVRD,YYND|Australia/Hobart:YBDG,YBLT,YBNS,YGLG,YHML,YHOT,YLIL,YLVT,YMAV,YMCO,YMEN,YMES,YMIA,YMMB,YMML,YMPC,YPID,YPOD,YSHT,YYRM|Australia/Lord_Howe:YLHI|Australia/Melbourne:YDPO,YFLI,YKII,YMHB,YMLT,YSRN,YWYY|Australia/Perth:YABA,YARG,YBLN,YBRM,YBUU,YBWX,YCAR,YCOY,YCUN,YDBY,YESP,YFDF,YFRT,YFTZ,YGEL,YHLC,YKBR,YLEO,YLST,YLTN,YMEK,YMNE,YMOG,YNRV,YNWN,YOLW,YPBO,YPEA,YPJT,YPKA,YPKG,YPKU,YPLM,YPPD,YPPH,YRTI,YSHK,YSOL,YTEF,YWBR,YWLU,YWYM|Australia/Sydney:YARM,YBKE,YBNA,YBTH,YCBA,YCBB,YCNK,YCNM,YCOM,YCWR,YGFN,YGLB,YGLI,YGTH,YIVL,YIVO,YLIS,YLRD,YMAY,YMDG,YMED,YMER,YMND,YMOR,YMRY,YNAR,YNBR,YORG,YPCE,YPEC,YPKS,YPMQ,YSBK,YSCB,YSCH,YSCN,YSCO,YSDU,YSNW,YSRI,YSSY,YSTW,YSWG,YTEM,YTLP,YTRE,YWCA,YWLG,YWLM,YWOL,YWVA,YXCM|Europe/Amsterdam:EHAL,EHAM,EHBD,EHBK,EHDL,EHDP,EHDR,EHEH,EHGG,EHGR,EHHO,EHHV,EHKD,EHLE,EHLW,EHMZ,EHRD,EHSB,EHSE,EHTE,EHTL,EHTW,EHTX,EHVB,EHVK,EHWO|Europe/Athens:LGAD,LGAG,LGAL,LGAT,LGAV,LGAX,LGBL,LGEL,LGHI,LGHL,LGIK,LGIO,LGIR,LGKA,LGKC,LGKF,LGKJ,LGKL,LGKM,LGKO,LGKP,LGKR,LGKS,LGKV,LGKY,LGKZ,LGLE,LGLM,LGLR,LGMG,LGMK,LGML,LGMT,LGNX,LGPA,LGPL,LGPZ,LGRD,LGRP,LGRX,LGSA,LGSK,LGSM,LGSO,LGSP,LGSR,LGST,LGSV,LGSY,LGTG,LGTL,LGTP,LGTS,LGTT,LGZA|Europe/Belgrade:BKPR,LYBE,LYNI,LYVR|Europe/Berlin:EDAB,EDAC,EDAD,EDAE,EDAH,EDAI,EDAJ,EDAK,EDAL,EDAM,EDAN,EDAQ,EDAS,EDAU,EDAV,EDAW,EDAX,EDAY,EDAZ,EDBC,EDBG,EDBH,EDBJ,EDBK,EDBM,EDBR,EDBT,EDCA,EDCB,EDCD,EDCG,EDCK,EDCL,EDCM,EDCO,EDCP,EDCS,EDCY,EDDB,EDDC,EDDE,EDDF,EDDG,EDDH,EDDI,EDDK,EDDL,EDDM,EDDN,EDDP,EDDR,EDDS,EDDT,EDDV,EDDW,EDFE,EDFH,EDFM,EDFQ,EDFV,EDFW,EDFZ,EDGE,EDGS,EDGZ,EDHB,EDHC,EDHE,EDHF,EDHI,EDHK,EDHL,EDHM,EDHN,EDHP,EDJA,EDKA,EDKL,EDKN,EDKO,EDKV,EDKZ,EDLA,EDLB,EDLD,EDLE,EDLF,EDLH,EDLI,EDLM,EDLN,EDLO,EDLP,EDLS,EDLT,EDLV,EDLW,EDMA,EDMB,EDME,EDML,EDMN,EDMO,EDMS,EDMT,EDMV,EDNL,EDNM,EDNR,EDNX,EDNY,EDOI,EDOJ,EDOP,EDOV,EDPA,EDPW,EDQD,EDQE,EDQF,EDQM,EDQT,EDRA,EDRB,EDRF,EDRI,EDRK,EDRN,EDRT,EDRV,EDRY,EDRZ,EDSB,EDTD,EDTF,EDTG,EDTK,EDTL,EDTM,EDTN,EDTY,EDUS,EDUW,EDVC,EDVE,EDVH,EDVI,EDVK,EDVM,EDVP,EDVR,EDVS,EDVU,EDVW,EDVY,EDWB,EDWC,EDWE,EDWF,EDWG,EDWH,EDWI,EDWJ,EDWK,EDWL,EDWM,EDWO,EDWQ,EDWR,EDWS,EDWV,EDWY,EDXB,EDXF,EDXH,EDXI,EDXM,EDXN,EDXO,EDXP,EDXQ,EDXR,EDXW,ETAD,ETAR,ETEU,ETHB,ETHC,ETHE,ETHF,ETHL,ETHM,ETHN,ETHR,ETHS,ETIC,ETID,ETIH,ETIN,ETMN,ETND,ETNG,ETNH,ETNJ,ETNL,ETNN,ETNP,ETNS,ETNT,ETNW,ETOI,ETOR,ETOU,ETSA,ETSB,ETSE,ETSF,ETSH,ETSI,ETSL,ETSN,ETUO|Europe/Bratislava:LZIB,LZKZ,LZMC,LZPP,LZSL,LZTN,LZTT,LZZI|Europe/Brussels:EBAW,EBBE,EBBL,EBBR,EBBX,EBCI,EBCV,EBEN,EBFN,EBFS,EBKT,EBKW,EBLG,EBNM,EBOS,EBSL,EBSP,EBST,EBSU,EBTN,EBUL,EBWE,EBZH,EBZR|Europe/Bucharest:LRAR,LRBC,LRBG,LRBM,LRBS,LRCK,LRCL,LRCS,LRCV,LRIA,LROD,LROP,LRSB,LRSM,LRSV,LRTC,LRTM,LRTR,LRTZ|Europe/Budapest:LHBP,LHDC,LHKE,LHNY,LHOY,LHPA,LHPP,LHPR,LHSA,LHSM,LHSN,LHTA|Europe/Chisinau:LUBL,LUKK|Europe/Copenhagen:EKAH,EKBI,EKCH,EKEB,EKEL,EKGH,EKHG,EKKA,EKKL,EKLS,EKMB,EKOD,EKPB,EKRK,EKRN,EKSB,EKSN,EKSP,EKSS,EKSV,EKTD,EKTS,EKVD,EKVH,EKVJ,EKYT|Europe/Dublin:EIBN,EICA,EICK,EICM,EIDL,EIDW,EIIM,EIIR,EIKN,EIKY,E" +
        "IME,EIMN,EINC,EINN,EISG,EIWF,EIWT|Europe/Gibraltar:LXGB|Europe/Guernsey:EGJA,EGJB|Europe/Helsinki:EFET,EFEU,EFHA,EFHE,EFHF,EFHK,EFHM,EFHN,EFHV,EFIK,EFIM,EFIT,EFIV,EFJO,EFJY,EFKA,EFKE,EFKI,EFKJ,EFKK,EFKM,EFKS,EFKT,EFKU,EFLA,EFLP,EFME,EFMI,EFNU,EFOU,EFPI,EFPO,EFPU,EFPY,EFRH,EFRN,EFRO,EFRY,EFSA,EFSE,EFSI,EFSO,EFTP,EFTS,EFTU,EFUT,EFVA,EFVR,EFYL|Europe/Isle_of_Man:EGNS|Europe/Istanbul:LTAB,LTAC,LTAD,LTAE,LTAF,LTAG,LTAH,LTAI,LTAJ,LTAK,LTAL,LTAN,LTAO,LTAP,LTAR,LTAS,LTAT,LTAU,LTAV,LTAW,LTAY,LTAZ,LTBA,LTBE,LTBF,LTBG,LTBH,LTBI,LTBJ,LTBK,LTBL,LTBM,LTBN,LTBO,LTBP,LTBQ,LTBR,LTBS,LTBT,LTBU,LTBV,LTBX,LTBY,LTBZ,LTCA,LTCC,LTCD,LTCE,LTCF,LTCG,LTCH,LTCI,LTCJ,LTCK,LTCL,LTCM,LTCN,LTCO,LTCP,LTCR,LTCS,LTCT,LTCU,LTCV,LTDA,LTFA,LTFB,LTFC,LTFD,LTFE,LTFH,LTFJ,LTGP|Europe/Jersey:EGJJ|Europe/Kaliningrad:UMKK|Europe/Kiev:UKBB,UKCC,UKCM,UKCW,UKDD,UKDE,UKDR,UKHH,UKHP,UKKE,UKKG,UKKK,UKKM,UKKV,UKLC,UKLH,UKLI,UKLL,UKLN,UKLR,UKLT,UKLU,UKOH,UKON,UKOO,UKRR,UKWW|Europe/Lisbon:LPAR,LPAV,LPBG,LPBJ,LPBR,LPCO,LPCS,LPCV,LPEV,LPFR,LPMA,LPMR,LPMT,LPOV,LPPM,LPPR,LPPS,LPPT,LPST,LPTN,LPVR,LPVZ|Europe/Ljubljana:LJCE,LJLJ,LJMB,LJPZ,LJSG|Europe/London:EGAA,EGAB,EGAC,EGAE,EGBB,EGBE,EGBG,EGBJ,EGBM,EGBN,EGBO,EGBP,EGBT,EGBW,EGCB,EGCC,EGCD,EGCF,EGCJ,EGCK,EGCN,EGCV,EGDA,EGDC,EGDL,EGDM,EGDR,EGDX,EGDY,EGEC,EGED,EGEF,EGEG,EGEN,EGEO,EGEP,EGER,EGES,EGET,EGEW,EGEY,EGFE,EGFF,EGFH,EGGD,EGGP,EGGW,EGHA,EGHC,EGHD,EGHE,EGHH,EGHI,EGHJ,EGHK,EGHL,EGHN,EGHP,EGHQ,EGHT,EGKA,EGKB,EGKK,EGKR,EGLC,EGLF,EGLJ,EGLK,EGLL,EGLM,EGLW,EGMC,EGMD,EGMH,EGMK,EGNB,EGNC,EGNE,EGNH,EGNJ,EGNL,EGNM,EGNO,EGNR,EGNT,EGNU,EGNV,EGNX,EGOD,EGOE,EGOS,EGOU,EGOV,EGOW,EGPA,EGPB,EGPC,EGPD,EGPE,EGPF,EGPH,EGPI,EGPK,EGPL,EGPM,EGPN,EGPO,EGPR,EGPT,EGPU,EGPW,EGQL,EGQS,EGSC,EGSF,EGSH,EGSM,EGSS,EGSU,EGSX,EGSY,EGTB,EGTC,EGTE,EGTF,EGTG,EGTK,EGTN,EGTO,EGTR,EGUB,EGUL,EGUN,EGUW,EGUY,EGVA,EGVN,EGVO,EGWC,EGWU,EGXC,EGXD,EGXE,EGXG,EGXH,EGXJ,EGXP,EGXT,EGXU,EGXW,EGXZ,EGYD,EGYE,EGYM,LCRA|Europe/Luxembourg:ELLX|Europe/Madrid:GEML,LEAB,LEAL,LEAM,LEAS,LEBA,LEBB,LEBG,LEBL,LEBZ,LECD,LECO,LEDA,LEFM,LEGA,LEGE,LEGR,LEGT,LEHC,LEIB,LEJR,LELC,LELL,LELN,LELO,LEMD,LEMG,LEMH,LEMO,LEOC,LEPA,LEPP,LERI,LERL,LERS,LERT,LESA,LESB,LESL,LESO,LEST,LESU,LETO,LEVC,LEVD,LEVT,LEVX,LEXJ,LEZG,LEZL|Europe/Malta:LMMG,LMML|Europe/Mariehamn:EFMA|Europe/Minsk:UMBB,UMGG,UMII,UMMB,UMMG,UMMM,UMMS,UMOO|Europe/Moscow:ULAA,ULAE,ULAH,ULAL,ULAM,ULAS,ULBC,ULDD,ULKK,ULLI,ULMK,ULMM,ULOL,ULOO,ULPB,ULPW,ULWU,ULWW,URKA,URKE,URKG,URKK,URMG,URML,URMM,URMN,URMO,URMS,URMT,URRP,URRT,URSS,URWI,URWW,USKK,UUBA,UUBB,UUBC,UUBD,UUBI,UUBK,UUBL,UUBP,UUBW,UUDD,UUDG,UUDL,UUEE,UUEM,UUMO,UUMU,UUOB,UUOK,UUOL,UUOO,UUOS,UUOT,UUWW,UUYH,UUYP,UUYS,UUYW,UUYX,UUYY,UWGG,UWKB,UWKD,UWKE,UWKJ,UWKS,UWPP,UWPS,UWSB,UWSS,XLLN|Europe/Oslo:ENAL,ENAN,ENAT,ENBM,ENBN,ENBO,ENBR,ENBS,ENBV,ENCN,ENDI,ENDU,ENEV,ENFB,ENFG,ENFL,ENGM,ENHA,ENHD,ENHF,ENHK,ENHV,ENKB,ENKJ,ENKR,ENLI,ENLK,ENMH,ENML,ENMS,ENNA,ENNK,ENNM,ENNO,ENOL,ENOV,ENRA,ENRI,ENRK,ENRM,ENRO,ENRS,ENRY,ENSD,ENSG,ENSH,ENSK,ENSN,ENSO,ENSR,ENSS,ENST,ENTC,ENTO,ENVA,ENVD,ENVR,ENZV|Europe/Paris:LFAC,LFAG,LFAI,LFAO,LFAQ,LFAT,LFAV,LFAY,LFBA,LFBC,LFBD,LFBE,LFBF,LFBG,LFBH,LFBI,LFBK,LFBL,LFBM,LFBN,LFBO,LFBP,LFBR,LFBT,LFBU,LFBX,LFBZ,LFCC,LFCD,LFCG,LFCH,LFCI,LFCK,LFCL,LFCM,LFCQ,LFCR,LFCU,LFCW,LFCY,LFCZ,LFDA,LFDB,LFDH,LFDI,LFDJ,LFDM,LFDN,LFEC,LFED,LFEH,LFES,LFEW,LFEY,LFFE,LFFH,LFFI,LFFN,LFFQ,LFGA,LFGC,LFGF,LFGJ,LFGK,LFGO,LFGP,LFGW,LFHM,LFHO,LFHP,LFHQ,LFHS,LFHV,LFHY,LFIF,LFIG,LFJL,LFJR,LFKB,LFKC,LFKF,LFKJ,LFKO,LFKS,LFKT,LFKX,LFLA,LFLB,LFLC,LFLD,LFLE,LFLH,LFLI,LFLJ,LFLL,LFLM,LFLN,LFLO,LFLP,LFLS,LFLT,LFLU,LFLV,LFLW,LFLX,LFLY,LFMA,LFMC,LFMD,LFMH,LFMI,LFMK,LFML,LFMN,LFMO,LFMP,LFMQ,LFMS,LFMT,LFMU,LFMV,LFMY,LFMZ,LFNB,LFNH,LFOA,LFOB,LFOC,LFOD,LFOE,LFOH,LFOI,LFOJ,LFOK,LFOP,LFOT,LFOU,LFOV,LFOZ,LFPB,LFPC,LFPE,LFPG,LFPK,LFPM,LFPN,LFPO,LFPT,LFPV,LFPZ,LFQA,LFQB,LFQC,LFQE,LFQF,LFQG,LFQI,LFQJ,LFQM,LFQP,LFQQ,LFQT,LFQV,LFQW,LFRB,LFRC,LFRD,LFRE,LFRF,LFRG,LFRH,LFRI,LFRJ,LFRK,LFRL,LFRM,LFRN,LFRO,LFRQ,LFRS,LFRT,LFRU,LFRV,LFRZ,LFSB,LFSC,LFSD,LFSF,LFSG,LFSH,LFSI,LFSL,LFSM,LFSN,LFSO,LFSP,LFSQ,LFSR,LFST,LFSX,LFTF,LFTH,LFTU,LFTW,LFTZ,LFXA,LFYD,LSGG|Europe/Podgorica:LYPG,LYTV|Europe/Prague:LKBE,LKBU,LKCS,LKCV,LKHK,LKHV,LKKB,LKKT,LKKU,LKKV,LKLN,LKMH,LKMT,LKNA,LKPD,LKPM,LKPO,LKPR,LKRO,LKSZ,LKTB,LKUL,LKVM,LKVO|Europe/Riga:EVLA,EVRA,EVVA|Europe/Rome:LIBA,LIBC,LIBD,LIBF,LIBG,LIBN,LIBP,LIBR,LIBV,LICA,LICB,LICC,LICD,LICG,LICJ,LICP,LICR,LICT,LICZ,LIEA,LIED,LIEE,LIEO,LIER,LIET,LILY,LIMA,LIMB,LIMC,LIME,LIMF,LIMG,LIMJ,LIML,LIMN,LIMP,LIMS,LIMW,LIMZ,LIPA,LIPB,LIPC,LIPE,LIPH,LIPI,LIPK,LIPL,LIPN,LIPO,LIPQ,LIPR,LIPS,LIPT,LIPU,LIPV,LIPX,LIPY,LIPZ,LIQS,LIRA,LIRE,LIRF,LIRG,LIRI,LIRJ,LIRL,LIRM,LIRN,LIRP,LIRQ,LIRS,LIRU,LIRV,LIRZ|Europe/Samara:URWA,USII,UWLL,UWLW,UWWW|Europe/Sarajevo:LQBK,LQMO,LQSA,LQTZ|Europe/Simferopol:UKFB,UKFF,UKFK|Europe/Skopje:LWOH,LWSK|Europe/Sofia:LBBG,LBGO,LBPD,LBSF,LBSZ,LBWN|Europe/Stockholm:ESCF,ESCK,ESCM,ESDF,ESFR,ESGG,ESGJ,ESGK,ESGL,ESGP,ESGR,ESGT,ESIA,ESIB,ESKB,ESKK,ESKM,ESKN,ESKV,ESMA,ESMG,ESMK,ESML,ESMO,ESMP,ESMQ,ESMS,ESMT,ESMV,ESMX,ESNA,ESNC,ESND,ESNF,ESNG,ESNH,ESNJ,ESNK,ESNL,ESNM,ESNN,ESNO,ESNP,ESNQ,ESNR,ESNS,ESNT,ESNU,ESNV,ESNX,ESNY,ESNZ,ESOE,ESOH,ESOK,ESOW,ESPA,ESPE,ESQO,ESSA,ESSB,ESSD,ESSE,ESSF,ESSK,ESSL,ESSP,ESST,ESSU,ESSV,ESSZ,ESTA,ESUD,ESUK,ESUP,ESUT|Europe/Tallinn:EECL,EEEI,EEKA,EEKE,EEKU,EEPU,EERU,EETN,EETU|Europe/Tirane:LATI|Europe/Vaduz:LSXB|Europe/Vienna:LOAG,LOAN,LOAV,LOGG,LOGO,LOIH,LOIJ,LOKN,LOLW,LOSM,LOWG,LOWI,LOWK,LOWL,LOWS,LOWW,LOWZ,LOXT,LOXZ|Europe/Vilnius:EYKA,EYKS,EYPA,EYPP,EYSA,EYSB,EYVI,EYVP|Europe/Warsaw:EPBA,EPBC,EPBY,EPGD,EPGO,EPIR,EPKK,EPKM,EPKO,EPKS,EPKT,EPLB,EPLK,EPLL,EPMB,EPMI,EPML,EPMO,EPOK,EPPO,EPPR,EPRA,EPRZ,EPSC,EPSD,EPSK,EPSN,EPWA,EPWR,EPZG|Europe/Zagreb:LDDU,LDLO,LDOC,LDOS,LDPL,LDRG,LDRI,LDSB,LDSP,LDVA,LDZA,LDZD,LDZU|Europe/Zurich:LSGC,LSGE,LSGK,LSGL,LSGN,LSGP,LSGR,LSGS,LSGY,LSMA,LSMD,LSME,LSMF,LSMI,LSML,LSMM,LSMP,LSPA,LSPM,LSPN,LSPO,LSPV,LSTA,LSTS,LSZA,LSZB,LSZC,LSZF,LSZG,LSZH,LSZJ,LSZK,LSZL,LSZP,LSZR,LSZS,LSZT|Indian/Antananarivo:FMME,FMMG,FMMI,FMMK,FMML,FMMN,FMMO,FMMR,FMMS,FMMT,FMMU,FMMV,FMMX,FMMZ,FMNA,FMNC,FMND,FMNE,FMNG,FMNH,FMNJ,FMNL,FMN" +
        "M,FMNN,FMNO,FMNP,FMNQ,FMNR,FMNS,FMNV,FMNW,FMNX,FMNZ,FMSD,FMSF,FMSG,FMSJ,FMSK,FMSL,FMSM,FMSR,FMST|Indian/Chagos:FJDG|Indian/Christmas:YPXM|Indian/Cocos:YPCC|Indian/Comoro:FMCH,FMCI,FMCN,FMCV|Indian/Mahe:FSAL,FSAS,FSDR,FSFA,FSIA,FSPP,FSSC|Indian/Maldives:VRMG,VRMH,VRMK,VRMM,VRMO,VRMT,VRMV|Indian/Mauritius:FIMP,FIMR|Indian/Mayotte:FMCZ|Indian/Reunion:FMEE,FMEP|Pacific/Apia:NSFA,NSFI,NSMA|Pacific/Auckland:NZAA,NZAP,NZAR,NZCH,NZDN,NZGB,NZGS,NZGT,NZHK,NZHN,NZHS,NZKI,NZKK,NZKT,NZLX,NZMC,NZMF,NZMK,NZMO,NZMS,NZNP,NZNR,NZNS,NZNV,NZOH,NZOU,NZPM,NZPN,NZPP,NZQN,NZRC,NZRO,NZRU,NZTG,NZTK,NZTL,NZTU,NZUK,NZWB,NZWF,NZWG,NZWK,NZWN,NZWO,NZWP,NZWR,NZWS,NZWT,NZWU|Pacific/Chatham:NZCI|Pacific/Easter:SCIP|Pacific/Efate:NVSA,NVSC,NVSD,NVSE,NVSF,NVSG,NVSH,NVSI,NVSL,NVSM,NVSN,NVSO,NVSP,NVSQ,NVSR,NVSS,NVST,NVSU,NVSV,NVSW,NVSX,NVSZ,NVVA,NVVB,NVVD,NVVF,NVVI,NVVV,NVVW|Pacific/Enderbury:PCIS|Pacific/Fiji:NFCI,NFFN,NFFO,NFKD,NFMA,NFMO,NFNA,NFNB,NFNG,NFNK,NFNL,NFNM,NFNO,NFNR,NFNS,NFVB|Pacific/Funafuti:NGFU|Pacific/Galapagos:SEGS,SEII,SEST|Pacific/Gambier:NTGJ|Pacific/Guadalcanal:AGAF,AGAR,AGAT,AGBT,AGGA,AGGC,AGGE,AGGF,AGGH,AGGI,AGGK,AGGL,AGGM,AGGN,AGGO,AGGR,AGGS,AGGT,AGGU,AGGV,AGGY,AGKG,AGRC,AGRM|Pacific/Guam:PGUA,PGUM|Pacific/Honolulu:HI07,PHBK,PHDH,PHHI,PHHN,PHJH,PHJR,PHKO,PHLI,PHLU,PHMK,PHMU,PHNG,PHNL,PHNY,PHOG,PHSF,PHTO,PHUP|Pacific/Johnston:PJON,PWAK|Pacific/Kosrae:PTSA|Pacific/Majuro:MLIP,PKMA,PKMJ,PKRO,PKWA,UJAP|Pacific/Marquesas:NTMD,NTMN,NTMP,NTMU|Pacific/Midway:PMDY|Pacific/Nauru:ANYN|Pacific/Niue:NIUE|Pacific/Norfolk:YSNF|Pacific/Noumea:NWWA,NWWC,NWWD,NWWE,NWWK,NWWL,NWWM,NWWR,NWWU,NWWV,NWWW|Pacific/Pago_Pago:NSFQ,NSTU|Pacific/Palau:PTRO|Pacific/Ponape:PTPN|Pacific/Port_Moresby:AYBA,AYBK,AYBM,AYCH,AYDU,AYGA,AYGN,AYGR,AYHK,AYKI,AYKK,AYKM,AYKV,AYMD,AYMH,AYMN,AYMO,AYMR,AYMS,AYNZ,AYPY,AYTA,AYTB,AYTK,AYVN,AYWD,AYWK|Pacific/Rarotonga:NCAI,NCAT,NCMG,NCMH,NCMK,NCMR,NCPY,NCRG|Pacific/Saipan:PGRO,PGSN,PGWT|Pacific/Tahiti:NTAA,NTAT,NTAV,NTGA,NTGB,NTGC,NTGD,NTGF,NTGI,NTGK,NTGM,NTGP,NTGT,NTGU,NTGV,NTHE,NTKN,NTKR,NTTB,NTTE,NTTG,NTTH,NTTM,NTTP,NTTR|Pacific/Tarawa:NGAB,NGBR,NGKT,NGMA,NGMK,NGMN,NGNU,NGTA,NGTB,NGTM,NGTO,NGTR,NGTS,NGTU|Pacific/Tongatapu:NFTE,NFTF,NFTL,NFTO,NFTP,NFTV|Pacific/Truk:PTKK,PTYA|Pacific/Wallis:NLWF,NLWW";
    static final String FUSOS_IATA =
        "Africa/Abidjan:ABJ,ASK,BYK,DJO,HGO,MJC,SPY|Africa/Accra:ACC,KMS,NYI,TKD,TML|Africa/Addis_Ababa:ABK,ADD,AMH,ASO,AWA,AXU,BCO,BEI,BJR,DBM,DBT,DEM,DIR,DSE,GDE,GDQ,GMB,GOB,GOR,HUE,JIJ,JIM,LLI,MKS,MQX,MTF,QHR,TIE|Africa/Algiers:AAE,ALG,AZR,BFW,BJA,BLJ,BMW,BSK,BUJ,CBH,CFK,CZL,DJG,ELG,ELU,GHA,GJL,HME,HRM,IAM,INZ,LOO,MUW,MZW,OGX,ORN,QDJ,QLD,QSF,TAF,TEE,TGR,TID,TIN,TLM,TMR,TMX,VVZ|Africa/Asmera:ASA,ASM,MSW|Africa/Bamako:BKO,GAQ,KSS,KYS,MZI,TOM|Africa/Bangui:BBT,BGF|Africa/Banjul:BJL|Africa/Bissau:OXB|Africa/Blantyre:BLZ,CMK,KBQ,KGJ,LIX,LLW,ZZU|Africa/Brazzaville:BZV,DIS,FTX,OUE,PNR|Africa/Bujumbura:BJM|Africa/Cairo:AAC,ABS,ALY,ASW,ATZ,CAI,CWE,DBB,EGH,ELT,GSQ,HBE,HMB,HRG,LXR,MUH,PSD,RMF,SKV,SSH,TCP|Africa/Casablanca:AGA,AHU,BEM,CMN,ERH,ESU,FEZ,GMD,MEK,NDR,NNA,OUD,OZG,OZZ,RAK,RBA,TNG,TTA,TTU,UAR|Africa/Conakry:CKY,FAA,FIG,KSI,LEK|Africa/Dakar:BXE,CSK,DKR,KGG,KLC,MAX,TUD,XLS,ZIG|Africa/Dar_es_Salaam:ARK,BKZ,DAR,DOD,IRI,JRO,LDI,LKY,MFA,MUZ,MWZ,MYW,PMA,SEU,SGX,SHY,TBO,TGT,TKQ,ZNZ|Africa/Djibouti:JIB,OBC,TDJ|Africa/Douala:BFX,BPC,DLA,FOM,GOU,MVR,NGE,NSI,TKC,YAO|Africa/El_Aaiun:EUN,SMW,VIL|Africa/Freetown:BTE,FNA,GBK,HGS,KBS,KEN,WYE|Africa/Gaborone:BBK,FRW,GBE,GNZ,JWA,KHW,MUB,ORP,PKW,SWX,TLD|Africa/Harare:BFO,BUQ,BZH,GWE,HRE,HWN,KAB,MVZ,UTA,VFA|Africa/Johannesburg:AAM,ADY,AGZ,ALJ,BFN,BIY,CPT,DUR,ELS,FCB,GCJ,GRJ,HDS,HLA,HRS,JNB,JOH,KIM,KLZ,KMH,KXE,LAY,LLE,LTA,MBD,MGH,MQP,MZQ,NCS,NLP,NTY,OUH,OVG,PBZ,PCF,PHW,PLZ,PRY,PTG,PZB,QRA,RCB,ROD,SBU,SDB,SIS,SZK,ULD,UTN,UTT,UTW,VIR,VRE,VRU,WKF,ZEC|Africa/Juba:JUB,MAK,RBX,WUU|Africa/Kampala:EBB,RUA,SRT,ULU|Africa/Khartoum:ATB,DOG,EBD,EGN,ELF,KDX,KRT,KSL,PZU,RSS,UYL,WHF|Africa/Kigali:GOM,GYI,KGL,KME|Africa/Kinshasa:BDT,BOA,BSU,FDU,FIH,GMA,INO,KKW,KLI,KRZ,LIQ,MAT,MDK,MNB,NIO,NLO|Africa/Lagos:ABB,ABV,AKR,BNI,CBQ,ENU,IBA,ILR,JOS,KAD,KAN,LOS,MDI,MIU,MXJ,PHC,QOW,QRW,QUO,SKO,YOL,ZAR|Africa/Libreville:BMM,KOU,LBQ,LBV,MJL,MKU,MVB,MYB,OKN,OMB,OYE,POG,TCH|Africa/Lome:LFW,LRL|Africa/Luanda:BUG,CAB,CBT,DUE,GXG,KNP,LAD,LBZ,LUO,MEG,MSZ,NOV,NZA,PBN,SDD,SPP,SSY,SVP,SZA,UGO,VHC,VPE,XGN|Africa/Lubumbashi:BKY,BUX,BZU,FBM,FKI,FMI,IRP,KGA,KMN,KND,KWZ,LJA,MJM,PFR,TSH|Africa/Lusaka:CGJ,CIP,KAA,KIW,LUN,LVI,MFU,MNR,NLA,ZKB|Africa/Malabo:BSG,SSG|Africa/Maputo:APL,BEW,FXO,IHC,INH,LFB,MNC,MPM,MUD,MZB,POL,TET,UEL,VNX,VPY,VXC|Africa/Maseru:MSU|Africa/Mbabane:MTS|Africa/Mogadishu:ALU,BBO,BSA,BUO,GLK,HGA,KMU,MGQ|Africa/Monrovia:CPA,MLW,ROB|Africa/Nairobi:ASV,EDL,GAS,GGM,HOA,ILU,JJM,KEY,KIS,KTL,LAU,LKG,LOK,MBA,MRE,MYD,NBO,NYE,NYK,OYL,UAS,UKA,WIL,WJR|Africa/Ndjamena:AEH,AMC,FYT,MQQ,NDJ,SRH|Africa/Niamey:AJY,MFQ,NIM,THZ,ZND|Africa/Nouakchott:AEO,ATR,EMN,KED,KFA,NDB,NKC,OUZ,SEY,TIY|Africa/Ouagadougou:BOY,OUA|Africa/Porto-Novo:COO|Africa/Sao_Tome:PCP,TMS|Africa/Tripoli:AKF,BEN,GHT,HUQ,LAQ,LMQ,LTD,MJI,SEB,SRX,TIP,TOB|Africa/Tunis:DJE,EBM,GAE,GAF,MIR,NBE,SFA,TBJ,TOE,TUN|Africa/Windhoek:ERS,GFY,KMP,LUD,MPA,NDU,OKF,OKU,OMD,OND,SWP,TSB,WDH,WVB|America/Adak:ADK,AKB,SYA|America/Anchorage:ABL,ADQ,AET,AGN,AIN,AKI,AKK,AKN,AKP,ANC,ANI,ANN,ANV,ARC,ATK,AUK,BET,BIG,BKC,BMX,BRW,BTI,BTT,CDB,CDV,CEM,CHU,CIK,CYF,CYT,CZF,DLG,DRG,DUT,EAA,EDF,EEK,EGX,EHM,EIL,ELI,ELV,EMK,ENA,FAI,FBK,FNR,FRN,FYU,GAL,GAM,GKN,GLV,GST,HCR,HNH,HNS,HOM,HPB,HSL,HUS,HYG,IAN,IGG,IKO,ILI,IRC,JNU,KAL,KFP,KGK,KKA,KKH,KLG,KLN,KLW,KMO,KNW,KOT,KPC,KPN,KPV,KQA,KSM,KTN,KTS,KUK,KVC,KVL,KWK,KWN,KWT,KYK,KYU,LMA,LUR,MCG,MCL,MLL,MLY,MOU,MRI,MTM,MYU,NCN,NIB,NLG,NME,NNL,NUI,NUL,OBU,OME,OOK,ORT,ORV,OTZ,PAQ,PIP,PIZ,PKA,PML,PPC,PSG,PTA,PTH,PTU,RBY,RSH,SCC,SCM,SDP,SGY,SHG,SHH,SHX,SIT,SKK,SLQ,SMK,SNP,STG,SVA,SVW,SWD,SXQ,TKA,TKJ,TLA,TLJ,TNC,TOG,UNK,UTO,UUK,VAK,VDZ,VEE,WAA,WBQ,WKK,WLK,WMO,WNA,WRG,WSN,WTK,YAK|America/Anguilla:AXA|America/Antigua:ANU,BBQ|America/Argentina/La_Rioja:IRJ|America/Argentina/Rio_Gallegos:FTE,GGS,ING,LHS,PMQ,PUD,RGL,RZA,ULA|America/Argentina/Salta:APZ,BRC,CPC,CUT,EHL,GNR,GPO,HOS,IGB,NQN,OES,ORA,RDS,RSA,SGV,SLA,TTG,VDM|America/Argentina/San_Juan:UAQ|America/Argentina/San_Luis:LUQ,VME|America/Argentina/Tucuman:TUC|America/Argentina/Ushuaia:RGA,USH|America/Aruba:AUA|America/Asuncion:AGT,ASU,AYO,CIO,ESG,PIL,PJC|America/Barbados:BGI|America/Belem:ATM,BEL,BVS,CDJ,CKS,CMP,ITB,JCR,MAB,MEU,OIA,ORX,RDC,SFK,STM,SXX,TMT,TUR|America/Belize:BZE,SPR|America/Blanc-Sablon:YBX,YHR,YIF,ZGS,ZKG,ZLT,ZTB|America/Boa_Vista:BAZ,BVB,BVH,CAF,CIZ,ERN,FBA,GJM,HUW,IRZ,ITA,JPR,LBR,MAO,MBZ,MNX,NVP,OAL,OLC,PIN,PLL,PVH,RBB,SJL,TBT,TFF|America/Bogota:ACD,ACR,ADZ,APO,AUC,AXM,BAQ,BGA,BOG,BSC,BUN,CAQ,CLO,COG,CPB,CRC,CTG,CUC,CZU,EBG,EJA,ELB,EOH,EYP,FLA,GIR,GPI,IBE,IPI,LET,LPD,LQM,MCJ,MDE,MGN,MQU,MTR,MVP,MZL,NQU,NVA,OCV,OTU,PCR,PDA,PEI,PPN,PSO,PTX,PUU,PVA,RCH,RVE,SJE,SMR,SVI,TCO,TLU,TME,UIB,ULQ,VGZ,VUP,VVC|America/Buenos_Aires:AEP,BHI,CSZ,EPA,EZE,FDO,JNI,LPG,MDQ,NEC,OVR,OYO,PEH,SST,TDL,VLG|America/Campo_Grande:AFL,BPG,BYO,CFO,CGB,CGR,CMG,DMT,DOU,OPS,PMG,ROO,STZ,SXO,TJL|America/Cancun:CTM,CUN,CZM,ISJ|America/Caracas:AAO,AGV,BLA,BNS,BRM,CAJ,CBL,CCS,CLZ,CUM,CUP,CXA,CZE,EOR,EOZ,GDO,GUI,GUQ,HGE,ICC,LFR,LRV,LSP,MAR,MRD,MUN,MYC,PBL,PMV,PTM,PYH,PZO,SBB,SCI,SFD,SNF,SNV,SOM,STB,STD,SVZ,TMO,TUV,VCR,VDP,VIG,VLN,VLV|America/Catamarca:ARR,CRD,CTC,EQS,JSM,PMY,REL|America/Cayenne:CAY,GSI,LDX,MPY,OYP,XAU|America/Cayman:CYB,GCM,LYB|America/Chicago:AAP,ABI,ABR,ACT,ADM,ADS,ADT,AEX,AFW,AIZ,ALI,ALO,AMA,ANB,ARA,ARV,ATW,ATY,AUO,AUS,AUW,BAD,BDE,BEC,BFM,BHM,BIS,BIX,BJI,BKD,BKG,BLV,BMI,BMT,BNA,BPT,BRD,BRL,BRO,BTR,BWG,BYH,CBM,CDS,CEW,CFD,CGI,CGX,CID,CKV,CLL,CMI,CNW,COT,COU,CRP,CSM,CUH,CWA,CWI,CXO,DAL,DBQ,DDC,DEC,DFW,DHN,DHT,DLF,DLH,DNV,DPA,DRI,DRT,DSI,DSM,DTN,DUC,DVL,DWH,DYS,EAU,ECP,EFD,EGV,ELD,EMP,END,ENW,EOK,ERV,ESF,EUF,EVV,EWK,FAR,FCM,FLD,FLV,FOD,FOE,FRI,FSD,FSI,FSM,FST,FTW,FWH,FYV,GAD,GBD,GCK,GFK,GGG,GLH,GLS,GPT,GPZ,GRB,GRI,GRK,GRM,GTR,GUF,GVT,GWO,GYY,HBG,HBR,HIB,HLR,HON,HOP,HOT,HOU,HRL,HRO,HSV,HUA,HUT,HYS,IAB,IAH,ICT,IKK,IMT,INK,INL,IOW,IRB,IRK,ISN,ISW,IWS,JAN,JBR,JCI,JEF,JLN,JMS,JOT,JVL,LAW,LBB,LBF,LBL,LCH,LFK,LFT,LIT,LJN,LNK,LNR,LOT,LRD,LRF,LSE,LTS,LWC,LYU,MAF,MCI,MCK,MCW,MDW,MEI,MEM,MFE,MFI,MGC,MGM,MHK,MIB,MKC,MKE,MKL,MLC,MLI,MLU,MNM,MOB,MOT,MQY,MSL,MSN,MSP,MSY,MWA,MWC,MWL,MXF,NBG,NEW,NPA,NQA,NQI,NSE,OFF,OJC" +
        ",OKC,OKM,OLV,OMA,ORD,OSH,OWB,OZA,PAH,PAM,PBF,PEQ,PFN,PIA,PIB,PIR,PMB,PNC,PNS,POE,POF,PSX,PWA,PWK,RAC,RBD,RDR,RFD,RHI,RKP,RND,RST,RVS,SAT,SBM,SEM,SEP,SGF,SGR,SHV,SIK,SJT,SKF,SLN,SPI,SPS,SPW,STC,STE,STJ,STL,STP,SUS,SUX,SWO,SZL,TBN,TCL,TIK,TOP,TPL,TUL,TUP,TVF,TXK,TYR,UGN,UIN,UOS,UTM,UVA,VCT,VOK,VPS,VYS,WLD,XNA,YKN|America/Coral_Harbour:YIB,YPL,YZS|America/Cordoba:AOL,CNQ,COC,COR,ELO,FMA,GHU,IGR,MCS,OYA,PRA,PRQ,PSS,RCQ,RCU,RES,RHD,ROS,SDE,SFN,UZU,VDR|America/Costa_Rica:BAI,BCL,DRK,FON,GLF,GPL,JAP,LIO,LIR,LSL,NOB,OTR,PBP,PJM,PLD,PMZ,SJO,SYQ,TMU,TOO,TTQ,XQP|America/Curacao:BON,CUR,EUX,SAB,SXM|America/Dawson_Creek:YDQ,YXJ|America/Denver:ABQ,AIA,AKO,ALM,ALS,APA,ASE,BCE,BFF,BFK,BIF,BIL,BJC,BMC,BOI,BTM,BZN,CDC,CDR,CEZ,CNM,CNY,COD,COS,CPR,CTB,CVN,CVS,CYS,DEN,DIK,DRO,DTA,EGE,ELP,ENV,EVW,FBR,FCA,FCS,FMN,FNL,GCC,GDV,GGW,GJT,GLD,GMV,GNT,GTF,GUC,GUP,HDN,HIF,HLN,HMN,HOB,HVR,IDA,JAC,LAA,LAM,LAR,LGU,LND,LRU,LVM,LVS,LWT,MLS,MSO,MTJ,MUO,MYL,OGD,OLF,ONO,PIH,PUB,PUC,PVU,RAP,RCA,RIL,RIW,RKS,ROW,RUI,RWL,SAA,SAF,SBS,SDY,SGU,SHR,SLC,SMN,SNY,SPF,STK,SUN,TCC,TCS,TEX,TWF,VEL,WBU,WRL,WSD,WYS|America/Dominica:DCF,DOM|America/Edmonton:LAK,YBB,YBY,YCB,YCK,YCO,YCT,YEG,YET,YEV,YFJ,YFR,YFS,YGH,YHI,YHK,YHY,YLE,YLL,YMM,YOA,YOD,YOJ,YOP,YPC,YPE,YPY,YQF,YQL,YQU,YRA,YRM,YSD,YSM,YSY,YUB,YVG,YVQ,YWJ,YWY,YXC,YXD,YXH,YYC,YYH,YZF,YZH,YZU,ZFM,ZFN|America/El_Salvador:SAL|America/Fortaleza:AJU,AUX,BPS,BRA,CAU,CLN,CPV,CRQ,FEN,FOR,GNM,GRP,IMP,IOS,JDO,JPA,LAZ,LEC,MCP,MCZ,MVF,MVS,NAT,OYK,PAV,PHB,PMW,PNB,PNZ,QIG,REC,SLZ,SSA,THE,UNA,VAL,VDC|America/Godthab:GOH,JAV,JCH,JEG,JFR,JGO,JHS,JJU,JNN,JNS,JQA,JSU,JUV,LLU,SFJ,UAK,UMD|America/Grand_Turk:GDT,MDS,NCA,PLS,SLX,XSC|America/Grenada:GND|America/Guadeloupe:BBR,DSD,GBJ,LSS,PTP,SFC|America/Guatemala:AAZ,AQB,CBV,FRS,GSJ,GUA,PBR,RER|America/Guayaquil:ATF,CUE,ESM,ETR,GYE,LOH,LTX,MCH,MEC,MRR,OCC,PTZ,PVO,SNC,TPC,TPN,TUA,UIO,XMS|America/Guyana:GEO,GFO,IMB,KAI,KAR,LTM,MHA,NAI,OGL,ORJ,USI|America/Halifax:YBI,YCH,YCL,YDP,YFC,YHO,YHZ,YMN,YNP,YQI,YQM,YQY,YRF,YRG,YSJ,YSO,YSU,YWK,YYG,YYR,YZX,ZBF,ZUM|America/Havana:AVI,BCA,BYM,CCC,CFG,CMW,CYO,GAO,GER,HAV,HOG,LCL,MOA,MZO,QPD,SCU,SNU,SZJ,TND,UPB,USS,VRA,VRO,VTU|America/Hermosillo:CEN,GYM,HMO,NOG,PPE|America/Jamaica:KIN,KTP,MBJ,NEG,OCJ,POT|America/Jujuy:JUJ|America/La_Paz:BJO,BYC,CBB,CCA,CIJ,GYA,LPB,ORU,POI,PSZ,PUR,RBQ,REY,RIB,SBL,SRE,SRJ,SRZ,TDD,TJA,UYU,VLM,VVI|America/Lima:ANS,AOP,AQP,ATA,AYP,CHH,CHM,CIX,CJA,CUZ,HUU,IBP,ILQ,IQT,JAU,JJI,JUL,LIM,NZC,PCL,PEM,PIO,PIU,TBP,TCQ,TGI,TPP,TRU,TYL,YMS|America/Los_Angeles:ACV,ALW,APC,AST,AVX,BAB,BFI,BFL,BLH,BLI,BNO,BUR,BYS,CCR,CEC,CIC,CLD,CLM,CLS,COE,CVO,CXL,DLS,EAT,EDW,EKO,ELY,ESD,EUG,FAT,FRD,FUL,GEG,GRF,HHR,HIO,HQM,HSH,HWD,INS,IPL,IYK,KLS,LAS,LAX,LGB,LKV,LMT,LPC,LPS,LSV,LVK,LWS,MAE,MCC,MCE,MER,MFR,MHR,MHV,MMH,MOD,MRY,MWH,MYV,NFL,NGZ,NJK,NKX,NLC,NOT,NTD,NUQ,NUW,NZJ,NZY,OAK,OAR,OCN,OLM,ONP,ONT,OTH,OTK,OXR,PAE,PAO,PDT,PDX,PMD,POC,PRZ,PSC,PSP,PUW,PWT,RAL,RBK,RBL,RDD,RDM,RIV,RMY,RNO,RNT,SAC,SAN,SBA,SBD,SBP,SCK,SDM,SEA,SEE,SFF,SFO,SHN,SJC,SKA,SLE,SMF,SMO,SMX,SNA,SQL,STS,SUU,TCM,TIW,TKF,TOA,TRM,TTD,TVL,UDD,VBG,VCV,VGT,VIS,VNY,WHP,XSD,YKM|America/Managua:BEF,BZA,MGA,NCR,PUZ,RFS,RNI,SIU,WSP|America/Martinique:FDF|America/Mazatlan:CJS,CUA,CUL,CUU,LAP,LMM,LTO,MZT,NCG,SJD,TPQ|America/Mendoza:AFA,LGS,MDZ|America/Mexico_City:ACA,ACN,AGU,BJX,CLQ,CME,CPE,CVJ,CVM,CYW,CZA,DGO,GDL,HUX,IZT,JAL,LOV,LZC,MAM,MEX,MID,MLM,MTT,MTY,NLD,NTR,OAX,PAZ,PBC,PDS,PVR,PXM,QRO,REX,SLP,SLW,SZT,TAM,TAP,TCN,TGZ,TLC,TRC,TSL,UPN,VER,VSA,ZCL,ZIH,ZLO,ZMM|America/Miquelon:FSP,MQC|America/Montevideo:CYR,DZO,MVD,PDP,RVY,STY|America/Montserrat:MNI|America/Nassau:ASD,ATC,AXP,BIM,CCZ,COX,CRI,DCT,ELH,FPO,GGT,GHB,GHC,IGA,LGI,MAY,MHH,MYG,NAS,NMC,PID,RCY,RSD,SAQ,SML,TBI,TCB,TYM,ZSA|America/New_York:AAF,ABE,ABY,ACK,ACY,ADW,AGC,AGS,AHN,AIK,AKC,ALB,AND,ANP,ANQ,AOH,AOO,APF,APG,APN,ARB,ART,ASH,ATL,ATO,AUG,AVL,AVO,AVP,AZO,BAF,BBX,BCT,BDL,BDR,BED,BFD,BFP,BFT,BGE,BGM,BGR,BHB,BID,BKL,BKW,BLF,BMG,BOS,BOW,BQK,BTV,BUF,BVY,BWI,CAE,CAK,CAR,CBE,CDN,CDW,CEF,CEU,CGF,CHA,CHO,CHS,CIU,CKB,CLE,CLT,CLW,CMH,CMX,COF,CON,CRE,CRW,CSG,CTH,CTY,CVG,DAB,DAN,DAY,DBN,DCA,DET,DKK,DNL,DNN,DOV,DRE,DTW,DUJ,DXR,DYL,ECA,ECG,EEN,EKN,ELM,ERI,ESC,ESN,EWB,EWN,EWR,EYW,FAF,FAY,FBG,FDY,FFA,FFO,FFT,FKL,FLL,FLO,FME,FMH,FMY,FNT,FOK,FPR,FRG,FRY,FTK,FTY,FWA,FXE,GAI,GDW,GED,GFL,GGE,GIF,GNV,GON,GQQ,GRR,GSB,GSO,GSP,GUS,GVL,HAO,HAR,HCW,HDI,HFD,HGR,HHH,HKY,HLG,HPN,HST,HTL,HTS,HUF,HUL,HVN,HWO,HYA,HZL,IAD,IAG,IKB,ILG,ILM,ILN,IMM,IND,INT,IPT,ISM,ISO,ISP,ITH,JAX,JFK,JHW,JRA,JRB,JST,JXN,LAF,LAL,LAN,LBE,LBT,LCK,LCQ,LDJ,LEB,LEW,LEX,LFI,LGA,LGC,LHV,LIY,LKP,LLY,LNA,LNN,LNS,LOU,LOZ,LSF,LUK,LWB,LWM,LYH,LZU,MBL,MBS,MCF,MCN,MCO,MDT,MEO,MFD,MGE,MGJ,MGW,MGY,MHT,MIA,MIE,MIV,MKG,MLB,MMI,MMU,MNZ,MPV,MQT,MRB,MRK,MRN,MSS,MTC,MTH,MTN,MUI,MVL,MVY,MYR,NCO,NEL,NGU,NHK,NIP,NQX,NTU,NXX,OAJ,OBE,OCA,OCF,OCW,OGS,OPF,ORF,ORH,ORL,OSC,OSU,OWD,OXC,PBG,PBI,PDK,PGD,PGV,PHD,PHF,PHK,PHL,PHN,PIE,PIM,PIT,PKB,PLN,PNE,POB,PPM,PQI,PSM,PTB,PTK,PVC,PVD,PVL,PWM,PYM,RDG,RDU,RIC,RKD,RKH,RME,RMG,ROA,ROC,RSW,RUT,RWI,SAV,SBN,SBY,SCE,SCH,SDF,SEF,SFB,SFZ,SGH,SHD,SKY,SLK,SMD,SME,SOP,SPG,SRQ,SSC,SSI,SUA,SVH,SVN,SWF,SYR,TEB,TIX,TLH,TMA,TMB,TNT,TOC,TOL,TPA,TRI,TTN,TVC,TVI,TYS,USA,UST,VAD,VLD,VNC,VQQ,VRB,WAL,WBW,WDR,WFK,WRB,WRI,WST,WWD,YIP,YNG,ZPH|America/Panama:BLB,BOC,CHX,CTD,DAV,JQE,ONX,PAC,PLP,PTY,PUE,SYP|America/Paramaribo:ABN,AGI,DRJ,ICK,MOJ,OEM,ORG,PBM,SMZ,TOT,WSO|America/Phoenix:AVW,AZA,BXK,CGZ,DGL,DMA,DUG,DVT,FHU,FLG,GCN,GYR,HII,INW,LUF,MSC,MZJ,OLS,PGA,PHX,PRC,SAD,SCF,SDX,SOW,TUS,YUM|America/Port-au-Prince:CAP,CYA,JAK,JEE,PAP,PAX|America/Port_of_Spain:POS,TAB|America/Puerto_Rico:ARE,BQN,CPX,FAJ,MAZ,NRR,PSE,SIG,SJU,VQS|America/Regina:YBE,YEN,YHB,YKY,YLJ,YMJ,YNL,YPA,YQR,YQV,YQW,YSF,YVC,YVT,YXE,YYN,ZFD,ZWL|America/Rio_Branco:CZS,RBR,TRQ|America/Santiago:ANF,ARI,BBA,CCH,CCP,CJC,ESR,FFU,GXQ,IQQ,KNA,LSC,LSQ,MHC,PMC,PNT,PUQ,PZS,QRC,SCL,VLR,WCH,WPR,WPU,YAI,ZAL,ZOS,ZPC|America/Santo_Domingo:AZS,BRX,CBJ,COZ,HEX,JBQ,LRM,POP,PUJ,SDQ,STI|America/Sao_Paulo:AAX,AQA,ARU,BAU,BFH,BGX,BJP,BNU,BSB,CAC,CAW,CCI,CCM,CFB,CFC,CGH,CLV,CNF,CPQ,CWB,CXJ,DTI,ERM,FBE,FLN,FRC,GEL,GIG,GPB,GRU,GUJ,GVR,GYN,IGU," +
        "IPN,ITR,IZA,JCB,JDF,JOI,JTC,LAJ,LDB,LIP,MEA,MGF,MII,MOC,MQH,NVT,PET,PFB,PLU,POA,POJ,POO,PPB,QCJ,QNV,QPS,QSC,RAO,RIA,RVD,SDU,SJK,SJP,SNZ,SOD,SRA,SSZ,TEC,TOW,UBA,UDI,UMU,URG,VAG,VCP,VIX,XAP|America/Scoresbysund:CNP,OBY|America/St_Johns:YAY,YDF,YFX,YHA,YJT,YMH,YQX,YWM,YYT|America/St_Kitts:NEV,SKB|America/St_Lucia:SLU,UVF|America/St_Thomas:SPB,STT,STX|America/St_Vincent:BQU,CIW,MQS,SVD,UNI|America/Tegucigalpa:AHS,BHG,GJA,LCE,PEU,RTB,SAP,TEA,TGU,TJI,UII|America/Thule:NAQ,THU|America/Tijuana:ESE,GUB,MXL,SFH,TIJ|America/Toronto:AKV,KIF,SUR,WNN,XGR,XKS,YAM,YAT,YBC,YBG,YCC,YCM,YCN,YCY,YEL,YEM,YER,YFA,YFB,YFE,YFH,YGK,YGL,YGP,YGQ,YGR,YGT,YGV,YGW,YGZ,YHF,YHM,YHN,YHU,YIK,YIO,YJN,YKF,YKG,YKL,YKQ,YKU,YKX,YKZ,YLC,YLD,YLH,YLK,YLT,YMG,YMO,YMT,YMW,YMX,YNA,YNC,YND,YNM,YNS,YOG,YOO,YOW,YPD,YPH,YPJ,YPN,YPO,YPQ,YPX,YQA,YQB,YQC,YQG,YQN,YQT,YRI,YRJ,YRQ,YSB,YSC,YSP,YSR,YTA,YTE,YTF,YTM,YTQ,YTR,YTS,YTZ,YUD,YUL,YUX,YUY,YVB,YVM,YVO,YVP,YVV,YWA,YWB,YWP,YXK,YXP,YXR,YXU,YXZ,YYB,YYU,YYW,YYY,YYZ,YZD,YZE,YZG,YZR,YZV,ZBM,ZEM,ZKE|America/Tortola:EIS,VIJ|America/Vancouver:CXH,QBC,YAA,YAZ,YBL,YBO,YBW,YCD,YCG,YCW,YDA,YDB,YDL,YDT,YGB,YGG,YKA,YLW,YLY,YMA,YOC,YPR,YPW,YQH,YQQ,YQZ,YRV,YVR,YWH,YWL,YWS,YXS,YXT,YXX,YXY,YYD,YYE,YYF,YYJ,YZP,YZT,YZW,YZZ,ZFA,ZMH,ZMT,ZNA,ZSW|America/Winnipeg:ILF,KEW,MSA,XBE,XLB,XSI,XTL,YAB,YAC,YAG,YAX,YBK,YBR,YBT,YBV,YCR,YCS,YDN,YEK,YEU,YFO,YGM,YGO,YGX,YHD,YHP,YIV,YNE,YNO,YOH,YPG,YPM,YQD,YQK,YRB,YRL,YRS,YRT,YST,YTH,YTL,YUT,YVZ,YWG,YXL,YXN,YYL,YYQ,ZAC,ZGI,ZGR,ZJN,ZPB,ZRJ,ZSJ,ZTM|Antarctica/South_Pole:TNM|Arctic/Longyearbyen:LYR|Asia/Aden:AAY,ADE,AXK,BHN,GXF,HOD,RIY,SAH,SCT,TAI|Asia/Amman:ADJ,AMM,AQJ,OMF|Asia/Anadyr:DYR,KVM,PKC,PVS|Asia/Ashgabat:ASB,CRZ,KRW,MYP,TAZ|Asia/Baghdad:BGW,BSR,EBL,IQA,ISU,KIK,NJF,OSM,TQD,XQC|Asia/Bahrain:BAH|Asia/Baku:GBB,GYD,KVD,LLK,NAJ,ZTU|Asia/Bangkok:BFV,BKK,CEI,CJM,CNX,DMK,HDY,HGN,HHQ,HKT,KBV,KDT,KKC,KOP,LOE,LPT,MAQ,NAK,NAW,NNT,NST,PAN,PHS,PHY,PRH,PXR,PYY,ROI,SGZ,SNO,TDX,THS,TKH,TKT,TST,UBP,UNN,URT,USM,UTH,UTP|Asia/Beirut:BEY,KYE|Asia/Bishkek:FRU,OSS|Asia/Brunei:BWN|Asia/Calcutta:AGR,AGX,AJL,AKD,AMD,ATQ,BBI,BDQ,BEK,BEP,BHJ,BHO,BHU,BKB,BLR,BOM,BPM,BUP,CBD,CCJ,CCU,CDP,CJB,COH,COK,DBD,DED,DEL,DHM,DIB,DIU,DMU,GAU,GAY,GOI,GOP,GUX,GWL,HBX,HJR,HSS,IDR,IMF,ISK,IXA,IXB,IXC,IXD,IXE,IXG,IXH,IXI,IXJ,IXK,IXL,IXM,IXP,IXR,IXS,IXU,IXV,IXW,IXY,IXZ,JAI,JDH,JGA,JLR,JRH,JSA,KLH,KNU,KTU,KUU,LKO,LUH,MAA,MYQ,MZU,NAG,NDC,NMB,PAB,PAT,PBD,PGH,PNQ,PNY,RAJ,RJA,RPR,RRK,SHL,SLV,SSE,STV,SXR,SXV,TEZ,TIR,TJV,TNI,TRV,TRZ,UDR,VGA,VNS,VTZ,ZER|Asia/Colombo:ACJ,ADP,BTC,CMB,GIU,HRI,JAF,KCT,RML,TRR,WRZ|Asia/Damascus:ALP,DAM,DEZ,KAC,LTK,PMS|Asia/Dhaka:BZL,CGP,CXB,DAC,IRD,JSR,RJH,SPD,ZYL|Asia/Dili:BCH,DIL,UAI|Asia/Dubai:AAN,AUH,AZI,DHF,DWC,DXB,FJR,NHD,RKT,SHJ,XSB|Asia/Dushanbe:DYU,KQT,LBD,TJU|Asia/Gaza:GZA|Asia/Hong_Kong:HHP,HKG|Asia/Hovd:HVD,ULG,ULO|Asia/Irkutsk:BTK,ERG,IKT,KCK,ODO,UIK,UKX,UUD|Asia/Jakarta:AEG,BDO,BKS,BTH,BTJ,CBN,CGK,CJN,CXP,DJB,DTB,DUM,FLZ,GNS,HLP,JOG,KNO,KTG,LSW,LSX,MES,MLG,MWK,NPO,NTX,PCB,PDG,PDO,PGK,PKN,PKU,PKY,PLM,PNK,PSU,RGT,SBG,SIQ,SMQ,SOC,SQG,SRG,SUB,TJQ,TKG,TNJ,TSY|Asia/Jayapura:AMQ,BIK,BUI,BXB,DJJ,FKQ,KNG,LII,LUV,MKQ,MKW,NBX,NTI,OTI,SEH,SOQ,TIM,TTE,WAR,WMX,WSR|Asia/Jerusalem:BEV,EIY,ETH,HFA,MIP,MTZ,RPN,SDV,TLV,VDA,VTM|Asia/Kabul:BIN,BST,CCN,FBD,HEA,JAA,KBL,KDH,KHT,MMZ,MZR,OAA,OAH,OAI,OAS,OAZ,TII,UND,ZAJ|Asia/Karachi:BDN,BHV,BHW,BNP,CJL,DBA,DEA,DSK,GIL,GWD,HDD,JAG,JIW,KDD,KDU,KHI,LHE,LYP,MFG,MJD,MUX,MWD,ORW,PAJ,PEW,PJG,PSI,PZH,RAZ,RYK,SDT,SKT,SKZ,SUL,SYW,TUK,UET,WAF,WNS,XJM|Asia/Katmandu:BDP,BHP,BHR,BIR,BJH,BJU,BWA,DHI,DNP,DOP,IMK,JKR,JMO,JUM,KEP,KTM,LDN,LUA,MEY,NGX,PKR,PPL,RHP,RUK,RUM,SIF,SKH,SYH,TMI,TPJ|Asia/Krasnoyarsk:ABA,BAX,DKS,EIE,HTG,IAA,KEJ,KJA,KYZ,NOZ,NSK,OVB,RGK,SWT,TGP,THX,TOF|Asia/Kuala_Lumpur:AOR,BBN,BKI,BKM,BLG,BTU,BWH,IPH,JHB,KBR,KCH,KTE,KUA,KUD,KUL,LBU,LDU,LGK,LGL,LKH,LMN,LWY,MKM,MKZ,MUR,MYY,MZV,ODN,PEN,PKG,RDN,SBW,SDK,SZB,TGG,TMG,TOD,TWU|Asia/Kuwait:KWI|Asia/Macau:MFM|Asia/Makassar:AMI,ARD,BDJ,BEJ,BMU,BPN,BTW,DPS,DTD,ENE,GTO,KDI,KOE,LBJ,LBW,LOP,LPU,LUW,MDC,MOF,MXB,NAH,NNX,PLW,PSJ,RTG,SQR,SRI,SWQ,TJG,TJS,TMC,TQQ,TRK,TSX,TTR,UPG,WGP|Asia/Manila:BAG,BCD,BQA,BXU,CBO,CEB,CGM,CRK,CRM,CYP,CYU,CYZ,DGT,DPL,DTE,DVO,EUQ,GES,IAO,ILO,JOL,KLO,LAO,LBX,LGP,MBO,MBT,MNL,MPH,MRQ,OMC,OZC,PAG,PPS,RXS,RZP,SFE,SFS,SJI,SUG,TAC,TAG,TBH,TDG,TUG,TWT,USU,VRC,WNP,ZAM|Asia/Muscat:KHS,MCT,MSH,SLL,TTH|Asia/Nicosia:ECN,LCA,PFO|Asia/Omsk:OMS|Asia/Oral:AKX,GUW,SCO,URA|Asia/Phnom_Penh:BBM,KOS,KTI,KZC,PNH,RBE,REP,TNX|Asia/Pyongyang:DSO,FNJ,RGO|Asia/Qatar:DIA,XJD|Asia/Qyzylorda:ALA,AYK,BXH,BXY,CIT,DMB,DZN,EKB,KGF,KOV,KSN,KZO,PLX,PPK,PWQ,TSE,UKK|Asia/Rangoon:AKY,BMO,BSX,HEH,HOX,KAW,KET,KHM,KMV,KYP,LIW,LSH,MDL,MGZ,MNU,MOE,MOG,MWQ,MYT,NMS,NMT,NYT,NYU,NYW,PAA,PBU,PKK,PRU,RGN,SNW,THL,TVY,VBA,VBP,XYE|Asia/Riyadh:ABT,AHB,AJF,AKH,AQI,BHH,DHA,DMM,EAM,EJH,ELQ,GIZ,HAS,HOF,JED,KMC,MED,QJB,RAE,RAH,RUH,SHW,SLF,TIF,TUI,TUU,ULH,URY,WAE,YNB|Asia/Saigon:BMV,CAH,CXR,DAD,DIN,DLI,HAN,HPH,HUI,NHA,PHA,PQC,PXU,SGN,SQH,TBB,UIH,VCA,VCL,VCS,VDH,VII,VKG|Asia/Samarkand:AFS,AZN,BHK,FEG,KSQ,NCU,NMA,NVI,SKD,TAS,TMJ,UGC|Asia/Seoul:CHF,CHN,CJJ,CJU,GMP,HIN,ICN,JDG,KAG,KPO,KUV,KWJ,MPK,MWX,OSN,PUS,RSU,SSN,SWU,TAE,USN,WJU,YEC,YNY|Asia/Shanghai:AAT,ACX,AEB,AKA,AKU,AOG,AQG,AVA,BAV,BFJ,BHY,BPE,BPX,BSD,CAN,CGD,CGO,CGQ,CHG,CIF,CIH,CKG,CNI,CSX,CTU,CZX,DAT,DAX,DCY,DDG,DIG,DLC,DLU,DNH,DOY,DQA,DSN,DYG,ENH,ENY,FOC,FUG,FUO,GOQ,GXH,GYS,GYU,HAK,HDG,HEK,HET,HFE,HGH,HIA,HJJ,HLD,HLH,HMI,HRB,HSN,HTN,HUZ,HYN,HZG,HZH,IQM,IQN,JDZ,JGD,JGN,JGS,JHG,JIQ,JIU,JJN,JMU,JNG,JNZ,JUH,JUZ,JXA,JZH,KCA,KGT,KHG,KHN,KJI,KMG,KOW,KRL,KRY,KWE,KWL,LCX,LDS,LHW,LJG,LLF,LLV,LNJ,LUM,LXA,LYA,LYG,LYI,LZH,LZO,LZY,MDG,MIG,MXZ,NAO,NAY,NBS,NDG,NGB,NGQ,NKG,NLT,NNG,NNY,NZH,OHE,PEK,PVG,PZI,RKZ,RLK,SHA,SHE,SHP,SIA,SJW,SWA,SYM,SYX,SZV,SZX,TAO,TCG,TCZ,TEN,TGO,THQ,TLQ,TNA,TNH,TSN,TXN,TYN,URC,UYN,WEF,WEH,WNZ,WUA,WUH,WUS,WUX,WUZ,WXN,XFN,XIC,XIL,XIY,XMN,XNN,XUZ,YBP,YCU,YIC,YIH,YIN,YIW,YNJ,YNT,YNZ,YTY,YUS,YZY,ZAT,ZHA,ZHY,ZUH,ZYI|Asia/Singapore:QPG,SIN,TGA,XSP|Asia/Srednekolymsk:CKH,CYX,GDX,MQJ,SEK,UUS,ZKP|Asia/Taipei:CMJ,CYI,GNI,HCN,HSZ,HUN,KHH,KNH,KYD,LZN,MFK,MZG,PIF,RMQ,TNN,TPE,TSA,TTT,TXG,WOT|Asia/Tbilisi:BU" +
        "S,KUT,SUI,TBS|Asia/Tehran:ABD,ACP,ACZ,ADU,AEU,AFZ,AJK,AKW,AWZ,AZD,BDH,BJB,BND,BUZ,BXR,CKT,CQD,DEF,FAZ,GBT,GCH,GZW,HDM,HDR,IFH,IFN,IHR,IIL,IKA,JAR,JWN,JYR,KER,KHD,KHK,KHY,KIH,KKS,KLM,KSH,LFM,LRR,LVP,MHD,MRX,NSH,OMH,OMI,PFQ,PGU,RAS,RJN,RUD,RZR,SDG,SRY,SXI,SYJ,SYZ,TBZ,TCX,THR,XBJ,YES,ZAH,ZBR|Asia/Thimphu:PBH|Asia/Tokyo:AGJ,AKJ,AOJ,ASJ,AXJ,AXT,CTS,DNA,FKJ,FKS,FUJ,FUK,GAJ,HAC,HHE,HIJ,HIW,HKD,HNA,HND,HSG,IBR,IKI,ISG,ITM,IWJ,IWO,IZO,KCZ,KIJ,KIX,KJP,KKJ,KKX,KMI,KMJ,KMQ,KOJ,KTD,KUH,KUM,MBE,MMB,MMD,MMJ,MMY,MSJ,MUS,MYE,MYJ,NGO,NGS,NJA,NKM,NRT,NTQ,OBO,OGN,OIM,OIR,OIT,OKA,OKD,OKE,OKI,OKJ,OKO,ONJ,QGU,RIS,RNJ,SDJ,SDS,SHB,SHI,SHM,SYO,TAK,TJH,TKN,TKS,TNE,TOY,TRA,TSJ,TTJ,UBJ,UEO,UKB,WKJ,YGJ|Asia/Ulaanbaatar:AVK,BYN,COQ,DLZ,LTI,MXV,UGA,ULN,ULZ|Asia/Vientiane:HOE,LPQ,LXG,NEU,ODY,PKZ,VNA,VTE,XKH,ZVK|Asia/Vladivostok:BQJ,KHV,KVR,KXK,OHO,USR,VVO|Asia/Yakutsk:ADH,BQS,GYG,HTA,IKS,KDY,MJZ,NER,OLZ,ONK,PYJ,SUY,SYS,ULK,UMS,YKS|Asia/Yekaterinburg:CEK,EYK,EZV,HMA,KGP,KRO,MQF,NFG,NJC,NOJ,NUX,NYA,NYM,OSW,OVS,PEE,RAT,REN,SGC,SLY,SVX,TJM,UFA,URJ|Asia/Yerevan:EVN,LWN|Atlantic/Azores:CVU,FLW,GRW,HOR,PDL,PIX,SJZ,SMA,TER|Atlantic/Bermuda:BDA|Atlantic/Canary:ACE,FUE,GMZ,LPA,SPC,TFN,TFS,VDE|Atlantic/Cape_Verde:BVC,MMO,RAI,SFL,SID,SNE,VXE|Atlantic/Faeroe:FAE|Atlantic/Reykjavik:AEY,BIU,EGS,GJR,GRY,HFN,HZK,IFJ,KEF,MVA,NOR,PFJ,RKV,SAK,SIJ,THO,VEY,VPN|Atlantic/St_Helena:ASI|Atlantic/Stanley:MPN,PSY|Australia/Adelaide:ADL,BHQ,CED,CPD,KGC,KYI,LGH,MGB,MOO,OLP,PEA,PLO,PUG,PXH,RMK,UMR,WYA|Australia/Brisbane:ABM,ACF,AUU,BBL,BCI,BDB,BDD,BEU,BKQ,BLT,BMP,BNE,BQL,BUC,BVI,CCL,CMA,CNC,CNJ,CNS,CTL,CTN,CUQ,DKI,DMD,EDR,EMD,GAH,GIC,GKL,GLT,HGD,HID,HTI,HVB,IFL,IRG,ISA,JCK,JHQ,KRB,KUG,KWM,LRE,LZR,MBH,MCY,MKY,MOV,MYI,NLF,NTN,OKR,OKY,ONG,OOL,PMK,PPP,RMA,ROK,SBR,SGO,SYU,TDR,THG,TSV,TWB,UBB,ULP,WEI,WIN,WNR,WSY,WTB,XMY,XTG|Australia/Darwin:ASP,AYQ,BRT,CDA,DRW,ELC,GOV,GTE,HOK,JAB,KFG,KTR,LEL,MCV,MGT,MNG,RAM,RPB,TCA,VCD,YUE|Australia/Hobart:AVV,BSJ,BXG,GEX,HLT,MBW,MEB,MEL,MHU,MQL,PTJ,SHT,XMC|Australia/Lord_Howe:LDH|Australia/Melbourne:BWT,DPO,FLS,HBA,KNS,LST,SRN|Australia/Perth:ALH,BME,BQB,BWB,CVQ,DRB,EPR,FIZ,FOS,GET,GYL,HCQ,JAD,KAX,KFE,KGI,KNX,KTA,LEA,LER,LNO,LVO,MJK,MKR,MMG,ONS,PBO,PER,PHE,RTS,RVT,SLJ,TEF,WME,WUN,WYN,ZNE|Australia/Sydney:ABX,ARM,BEO,BHS,BNK,BRK,BWU,CAZ,CBR,CDU,CES,CFS,CNB,COJ,CWT,DBO,DGE,GFF,GFN,GLI,GUL,IVR,LHG,LSY,MIM,MRZ,MTL,MYA,NAA,NOA,NRA,NSO,NTL,OAG,OOM,PKE,PQQ,SYD,TEM,TMW,TRO,WGA,WGE,WIO,WOL,XRH|Europe/Amsterdam:AMS,DHR,EIN,ENS,GLZ,GRQ,LEY,LID,LWR,MST,RTM,UTC,WOE|Europe/Athens:AGQ,AOK,ATH,AXD,CFU,CHQ,EFL,GPA,HER,HEW,IOA,JIK,JKH,JKL,JMK,JNX,JSH,JSI,JSY,JTR,JTY,KGS,KIT,KLX,KSJ,KSO,KVA,KZI,KZS,LRA,LRS,LXS,MJT,MLO,PAS,PKH,PVK,PYR,RHO,SKG,SKU,SMI,SPJ,VOL,ZTH|Europe/Belgrade:BEG,INI,PRN|Europe/Berlin:AAH,AGB,AGE,AOC,BBH,BBJ,BFE,BMK,BRE,BRV,BWE,BYU,CBU,CGN,CSO,DRS,DTM,DUS,EIB,EME,ERF,ESS,EUM,FCN,FDH,FEL,FKB,FLF,FMM,FMO,FRA,FRZ,GHF,GKE,GTI,GUT,GWT,HAJ,HAM,HDF,HEI,HGL,HHN,HOQ,IES,IGS,JUI,KEL,KOQ,KSF,KZG,LBC,LEJ,LGO,LHA,MGL,MHG,MUC,NOD,NRD,NRN,NUE,OBF,PAD,PEF,PSH,QEF,QXH,RBM,REB,RLG,RMS,SCN,SGE,SPM,STR,SXF,SZW,THF,TXL,URD,WBG,WIE,WVN,XFW,ZCN,ZMG,ZNF,ZQL,ZQW|Europe/Bratislava:BTS,ILZ,KSC,PZY,SLD,TAT|Europe/Brussels:ANR,BRU,CRL,KJK,LGG,OBL,OST|Europe/Bucharest:ARW,BAY,BBU,BCM,CLJ,CND,CRA,CSB,IAS,OMR,OTP,SBZ,SCV,SUJ,TCE,TGM,TSR|Europe/Budapest:BUD,DEB,PEV,SOB,TZR|Europe/Chisinau:BZY,KIV|Europe/Copenhagen:AAL,AAR,BLL,BYR,CNL,CPH,EBJ,KRP,MRW,ODE,RKE,RNN,SGD,SKS,SQW,STA,TED|Europe/Dublin:BYT,CFN,DUB,GWY,IIA,INQ,IOR,KIR,NNR,NOC,ORK,SNN,SXL,WAT|Europe/Gibraltar:GIB|Europe/Guernsey:ACI,GCI|Europe/Helsinki:ENF,HEL,HEM,HYV,IVL,JOE,JYV,KAJ,KAO,KAU,KEM,KEV,KHJ,KOK,KTQ,KTT,KUO,LPP,MIK,OUL,POR,QLF,RVN,SJY,SOT,SVL,TKU,TMP,UTI,VAA,VRK,YLI|Europe/Isle_of_Man:IOM|Europe/Istanbul:ADA,ADB,ADF,AFY,AJI,ANK,AOE,ASR,AYT,BAL,BDM,BGG,BJV,BTZ,BXN,BZI,CKZ,DIY,DLM,DNZ,EDO,ERC,ERZ,ESB,ESK,EZS,GNY,GZP,GZT,HTY,IGD,IGL,ISE,ISL,KCM,KCO,KFS,KSY,KYA,KZR,MLX,MQM,MSR,MZH,NAV,NKT,NOP,ONQ,SAW,SFQ,SXZ,SZF,TEQ,TJK,TZX,UAB,USQ,VAN,VAS,YEI|Europe/Jersey:JER|Europe/Kaliningrad:KGD|Europe/Kiev:CEJ,CKC,CWC,DNK,DOK,GML,HMJ,HRK,IEV,IFO,KBP,KGO,KHE,KWG,LWO,MPW,NLV,ODS,OZH,PLV,RWN,UCK,UDJ,VIN,VSG,ZTR|Europe/Lisbon:AVR,BGC,BGZ,BYJ,CAT,FAO,FNC,LIS,OPO,PRM,PXO,QLR,VRL,VSE|Europe/Ljubljana:LJU,MBX,POW|Europe/London:ABZ,ADX,AKT,BBP,BBS,BEB,BEQ,BEX,BFS,BHD,BHX,BLK,BOH,BQH,BRR,BRS,BWF,BZZ,CAL,CAX,CBG,CEG,CSA,CVT,CWL,DND,DSA,EDI,EMA,ENK,EOI,ESH,EXT,FAB,FFD,FIE,FZO,GBA,GLA,GLO,HAW,HRT,HUY,HYC,ILY,INV,ISC,KNF,KOI,KRH,LBA,LCY,LDY,LEQ,LGW,LHR,LKZ,LMO,LPL,LSI,LTN,LWK,LYE,LYM,LYX,MAN,MHZ,MME,MSE,NCL,NDY,NHT,NQT,NQY,NRL,NWI,OBN,ODH,OUK,OXF,PIK,PLH,PPW,PSL,PZE,QCY,QFO,QLA,QUY,RCS,SCS,SEN,SOU,SOY,SQZ,STN,SWS,SYY,TRE,UNT,VLY,WIC,WRT,WRY,WTN,YEO|Europe/Luxembourg:LUX|Europe/Madrid:ABC,AGP,ALC,BCN,BIO,BJZ,CQM,EAS,GRO,GRX,HSK,IBZ,ILD,LCG,LEI,LEN,LEU,MAD,MAH,MJV,MLN,ODB,OVD,OZP,PMI,PNA,QSA,REU,RGS,RJL,ROZ,SCQ,SDR,SLM,SVQ,TOJ,VGO,VIT,VLC,VLL,XRY,ZAZ|Europe/Malta:GZM,MLA|Europe/Mariehamn:MHQ|Europe/Minsk:BQT,GME,GNA,MHP,MSQ,MVQ,VTB|Europe/Moscow:AAQ,AER,AMV,ARH,BKA,BWO,BZK,CEE,CKL,CSH,CSY,DME,EGO,EIK,ESL,GDZ,GOJ,IAR,IGT,IWA,JOK,KLD,KLF,KMW,KRR,KSZ,KVK,KVX,KZN,LDG,LED,LPK,MCX,MMK,MRV,NAL,NBC,NNM,OGZ,OSF,PES,PEX,PEZ,PKV,ROV,RTW,RYB,SCW,SKX,STW,SVO,TBW,TGK,UCT,URS,USK,UTS,UUA,VGD,VKO,VKT,VLU,VOG,VOZ,VUS,ZIA|Europe/Oslo:AES,ALF,ANX,BDU,BGO,BJF,BNN,BOO,BVG,DLD,EVE,FAN,FBU,FRO,HAA,HAU,HFT,HMR,HOV,HVG,KKN,KRS,KSU,LKL,LKN,MEH,MJF,MOL,MQN,NTB,NVK,OLA,OSL,OSY,RET,RRS,RVK,RYG,SDN,SKE,SKN,SOG,SOJ,SRP,SSJ,SVG,SVJ,TOS,TRD,TRF,VAW,VDB,VDS,VRY|Europe/Paris:AGF,AJA,ANE,ANG,AUF,AUR,AVN,BES,BIA,BIQ,BOD,BOR,BOU,BSL,BVA,BVE,BYF,BZR,CCF,CDG,CEQ,CER,CET,CFE,CFR,CHR,CLY,CMF,CMR,CNG,CQF,CSF,CTT,CVF,DCM,DIJ,DLE,DNR,DOL,EBU,EDM,EGC,ENC,EPL,ETZ,EVX,FNI,FRJ,FSC,GFR,GNB,GVA,HZB,IDY,LAI,LBG,LBI,LBY,LDE,LDV,LEH,LIG,LIL,LME,LPY,LRH,LRT,LTQ,LTT,LVA,LYN,LYS,MCU,MEN,MFX,MPL,MRS,MVV,MXN,MZM,NCE,NCY,NIT,NTE,NVS,OBS,ORE,ORY,PGF,PGX,PIS,POX,PRP,PUF,QNJ,RCO,RDZ,RHE,RNE,RNS,RYN,SBK,SNR,SOZ,SXB,SYT,TLN,TLS,TNF,TUF,UIP,URO,VAF,VHY,VIY,VNE,XAB,XCR,XCZ,XME,XMW,XOG,XVS,ZAO|Europe/Podgorica:TGD,TIV|Europe/Prague:BRQ,KLV,OSR,PED,PRG,PRV,UHE,VOD|Europe/Riga:LPX,RIX," +
        "VNT|Europe/Rome:AHO,ALL,AOI,AOT,AVB,BDS,BGY,BLQ,BRI,BZO,CAG,CIA,CIY,CRV,CTA,CUF,DCI,EBA,FCO,FLR,FNU,FOG,FRL,GOA,GRS,LCC,LIN,LMP,MXP,NAP,NSY,OLB,PEG,PMF,PMO,PNL,PSA,PSR,QLT,QPA,QSR,REG,RMI,SAY,SUF,TAR,TPS,TRN,TRS,TSF,TTB,VBS,VCE,VIC,VRN|Europe/Samara:ASF,IJK,KUF,ULV,ULY|Europe/Sarajevo:BNX,OMO,SJJ,TZL|Europe/Simferopol:KHC,SIP,UKS|Europe/Skopje:OHD,SKP|Europe/Sofia:BOJ,GOZ,PDV,SOF,SZR,VAR|Europe/Stockholm:AGH,AJR,ARN,BLE,BMA,EKT,EVG,GEV,GOT,GSE,GVX,HAD,HFS,HLF,HMV,HUV,JKG,KID,KLR,KRF,KRN,KSD,KSK,KVB,LDK,LLA,LPI,LYC,MMX,MXX,NRK,NYO,OER,ORB,OSD,OSK,PJA,RNB,SDL,SFT,SOO,SQO,THN,TYF,UME,VBY,VHM,VST,VXO|Europe/Tallinn:EPU,KDL,TAY,TLL,URE|Europe/Tirane:TIA|Europe/Vienna:GRZ,HOH,INN,KLU,LNZ,SZG,VIE|Europe/Vilnius:HLJ,KUN,PLQ,PNV,SQQ,VNO|Europe/Warsaw:BZG,GDN,IEG,KRK,KTW,LCJ,LUZ,OSP,POZ,QYD,RDO,RZE,SZZ,WAW,WMI,WRO|Europe/Zagreb:BWK,DBV,LSZ,OSI,PUY,RJK,SPU,ZAD,ZAG|Europe/Zurich:ACH,BRN,BXO,EML,LUG,QLS,QNC,SIR,SMV,ZHI,ZIN,ZJI,ZRH|Indian/Antananarivo:AMB,ANM,ATJ,BMD,BPY,DIE,DWB,FTU,HVA,IVA,JVA,MJA,MJN,MNJ,MOQ,MXM,MXT,NOS,OVA,RVA,SMS,SVB,TLE,TMM,TNR,TVA,VOH,WAI,WAM,WAQ,WFI,WMA,WMN,WMP,WMR,WPB,WTA,WTS,WVK,ZVA,ZWA|Indian/Chagos:NKW|Indian/Christmas:XCH|Indian/Cocos:CCK|Indian/Comoro:AJN,HAH,NWA,YVA|Indian/Mahe:DES,PRI,SEZ|Indian/Maldives:GAN,GKK,HAQ,KDM,KDO,MLE,VAM|Indian/Mauritius:MRU,RRG|Indian/Mayotte:DZA|Indian/Reunion:RUN,ZSE|Pacific/Apia:APW,FGI,MXS|Pacific/Auckland:AKL,ALR,AMZ,BHE,CHC,DUD,GBZ,GIS,GTN,HKK,HLZ,IVC,KAT,KBZ,KKE,KTF,MFN,MON,MRO,MZP,NPE,NPL,NSN,OAM,OHA,PCN,PMR,PPQ,ROT,SZS,TEU,TIU,TRG,TUO,TWZ,WAG,WHK,WIR,WKA,WLG,WRE,WSZ,WTZ,ZQN|Pacific/Chatham:CHT|Pacific/Easter:IPC|Pacific/Efate:AUY,AWD,CCV,DLY,EAE,FTA,IPA,LNB,LNE,LOD,LPM,MTV,MWF,NUS,OLJ,PBJ,RCL,SLH,SON,SSR,SWJ,TAH,TGH,TOH,ULB,VLI,VLS,WLH,ZGU|Pacific/Enderbury:CIS|Pacific/Fiji:ICI,KDV,KXF,LBS,LEV,LKB,MFJ,MNF,NAN,NGI,PTF,RTA,SUV,SVU,TVU,VBV|Pacific/Funafuti:FUN|Pacific/Galapagos:GPS,IBB,SCY|Pacific/Gambier:GMR|Pacific/Guadalcanal:AFT,AKS,ATD,BAS,BPF,CHY,EGM,FRE,GZO,HIR,IRA,KGE,MBU,MNY,MUA,NNB,RBV,RIN,RNA,RNL,RUS,SCZ,VAO,XYA|Pacific/Guam:GUM,UAM|Pacific/Honolulu:BKH,BSF,HDH,HHI,HNL,HNM,ITO,JHM,JRF,KOA,LIH,LNY,LUP,MKK,MUE,NGF,OGG,UPP,WKL|Pacific/Johnston:AWK,JON|Pacific/Kosrae:KSA|Pacific/Majuro:ENT,KIO,KWA,MAJ,MIJ,UJE,UTK|Pacific/Marquesas:AUQ,NHV,UAH,UAP|Pacific/Midway:MDY|Pacific/Nauru:INU|Pacific/Niue:IUE|Pacific/Norfolk:NLK|Pacific/Noumea:BMY,GEA,ILP,KNQ,KOC,LIF,MEE,NOU,TGJ,TOU,UVE|Pacific/Pago_Pago:FTI,PPG|Pacific/Palau:ROR|Pacific/Ponape:PNI|Pacific/Port_Moresby:BUA,CMU,DAU,GKA,GUR,HGU,HKN,KMA,KRI,KVG,LAE,MAG,MAS,MDU,MIS,MXH,OPU,PNP,POM,RAB,TBG,TIZ,UNG,VAI,VMU,WBM,WWK|Pacific/Rarotonga:AIT,AIU,MGS,MHX,MOI,MUK,PYE,RAR|Pacific/Saipan:ROP,SPN,TIQ|Pacific/Tahiti:AAA,AHE,APK,AXR,BOB,FAV,FGU,HUH,KKR,MAU,MKP,MOZ,MVT,NIU,PKP,PPT,RFP,RGI,RVV,TIH,TKP,TKX,TTI,TUB,XMH|Pacific/Tarawa:ABF,AEA,AIS,BBG,BEZ,KUC,MNK,MTK,MZK,NIG,NON,TMN,TRW,TSU|Pacific/Tongatapu:EUA,HPA,NFO,NTT,TBU,VAV|Pacific/Truk:TKK,YAP|Pacific/Wallis:FUT,WLS";

    static final java.util.Map<String,String> cacheFuso = new java.util.HashMap<>();
    static String fusoDaTabela(String codigo, boolean icao) {
        if (codigo == null || codigo.trim().isEmpty()) return "";
        String cod = codigo.trim().toUpperCase(Locale.ROOT);
        String chave = (icao ? "I" : "A") + cod;
        synchronized (cacheFuso) {
            if (cacheFuso.containsKey(chave)) return cacheFuso.get(chave);
        }
        String tabela = icao ? FUSOS_ICAO : FUSOS_IATA;
        String achado = "";
        for (String grupo : tabela.split("\\|")) {
            int dois = grupo.indexOf(':');
            if (dois < 0) continue;
            String codigos = "," + grupo.substring(dois + 1) + ",";
            if (codigos.contains("," + cod + ",")) { achado = grupo.substring(0, dois); break; }
        }
        synchronized (cacheFuso) { cacheFuso.put(chave, achado); }
        return achado;
    }
    static char formatoDoTipo(String t) {
        if (t == null || t.isEmpty()) return 0;
        String busca = ";" + t + "=";
        int i = (";" + TIPOS_ICAO).indexOf(busca);
        if (i < 0) return 0;
        return (";" + TIPOS_ICAO).charAt(i + busca.length());
    }
    // Hora local origem/destino: só aeroporto conhecido, sem chute.
    String fusoAeroporto(String icao) {
        String daTabela = fusoDaTabela(icao, true);
        if (!daTabela.isEmpty()) return daTabela;
        switch (icao == null ? "" : icao.toUpperCase(Locale.ROOT)) {
            case "SBGR": case "SBSP": case "SBKP": case "SBRJ": case "SBGL":
            case "SBBR": case "SBCF": case "SBCT": case "SBPA": case "SBSV":
            case "SBRF": case "SBFZ": case "SBGO": case "SBFL": case "SBVT":
                return "America/Sao_Paulo";
            case "SBEG": case "SBBV": return "America/Manaus";
            case "SBBE": return "America/Belem";
            case "SBNT": case "SBJP": case "SBMO": return "America/Fortaleza";
            case "LPPT": return "Europe/Lisbon";
            case "LEMD": return "Europe/Madrid";
            case "EGLL": case "EGKK": return "Europe/London";
            case "LFPG": return "Europe/Paris";
            case "EDDF": return "Europe/Berlin";
            case "EHAM": return "Europe/Amsterdam";
            case "LIRF": return "Europe/Rome";
            case "KJFK": case "KEWR": case "KATL": case "KMIA": case "KBOS":
            case "KIAD": case "KCLT": case "KPHL": return "America/New_York";
            case "KORD": case "KDFW": case "KIAH": return "America/Chicago";
            case "KDEN": return "America/Denver";
            case "KLAX": case "KSFO": case "KSEA": case "KSAN": return "America/Los_Angeles";
            case "CYYZ": return "America/Toronto";
            case "MMMX": return "America/Mexico_City";
            case "SAEZ": return "America/Argentina/Buenos_Aires";
            case "SCEL": return "America/Santiago";
            case "SPJC": return "America/Lima";
            case "SKBO": return "America/Bogota";
            case "OMDB": return "Asia/Dubai";
            case "OTHH": return "Asia/Qatar";
            case "RJTT": case "RJAA": return "Asia/Tokyo";
            case "ZBAA": return "Asia/Shanghai";
            case "RKSI": return "Asia/Seoul";
            case "VHHH": return "Asia/Hong_Kong";
            case "WSSS": return "Asia/Singapore";
            case "YSSY": return "Australia/Sydney";
            case "NZAA": return "Pacific/Auckland";
            default: return "";
        }
    }
    String horaLocalAeroporto(Aeroporto ap) {
        String fuso = fusoAeroporto(ap.icao);
        if (fuso.isEmpty()) fuso = fusoDaTabela(ap.iata, false);
        if (fuso.isEmpty()) return "";
        try {
            java.time.ZonedDateTime agora = java.time.ZonedDateTime.now(java.time.ZoneId.of(fuso));
            return String.format(Locale.ROOT, "%02d:%02d", agora.getHour(), agora.getMinute());
        } catch (Exception e) { return ""; }
    }
    // Painel Mais: favoritos, céu agora e saúde das fontes.
    java.util.List<String[]> lerFavoritos() {
        java.util.List<String[]> out = new ArrayList<>();
        String bruto = getSharedPreferences(PREFS, MODE_PRIVATE).getString("favoritos", "");
        if (bruto == null || bruto.isEmpty()) return out;
        for (String item : bruto.split(";")) {
            String[] f = item.split("\\|", -1);
            if (f.length == 3 && out.size() < 30) {
                try {
                    double la = Double.parseDouble(f[1]), lo = Double.parseDouble(f[2]);
                    if (Double.isFinite(la) && Double.isFinite(lo)
                            && la >= -90 && la <= 90 && lo >= -180 && lo <= 180)
                        out.add(f);
                } catch (Exception ignored) {}
            }
        }
        return out;
    }
    void salvarFavoritos(java.util.List<String[]> favs) {
        StringBuilder sb = new StringBuilder();
        for (String[] f : favs) {
            if (sb.length() > 0) sb.append(";");
            sb.append(f[0].replace("|"," ").replace(";"," ")).append("|").append(f[1]).append("|").append(f[2]);
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("favoritos", sb.toString()).apply();
    }
    void salvarFavorito() {
        if (!centroEhLugar || !temPosicao) {
            Toast.makeText(this, tr("Busque um lugar primeiro, depois salve como favorito.","Search a place first, then save it as favorite.","Busca un lugar primero y guárdalo como favorito."), Toast.LENGTH_LONG).show();
            return;
        }
        java.util.List<String[]> favs = lerFavoritos();
        if (favs.size() >= 30) {
            Toast.makeText(this, tr("Favoritos cheios (30). Apague um pra salvar outro.","Favorites full (30). Delete one to save another.","Favoritos llenos (30). Borra uno para guardar otro."), Toast.LENGTH_LONG).show();
            return;
        }
        for (String[] f : favs)
            if (Math.abs(Double.parseDouble(f[1]) - centroLat) < 0.001
                    && Math.abs(Double.parseDouble(f[2]) - centroLon) < 0.001) {
                Toast.makeText(this, tr("Esse lugar já está nos favoritos.","That place is already a favorite.","Ese lugar ya está en favoritos."), Toast.LENGTH_SHORT).show();
                return;
            }
        favs.add(new String[]{centroNome, String.valueOf(centroLat), String.valueOf(centroLon)});
        salvarFavoritos(favs);
        atualizarPainelMais();
    }
    void aplicarFavorito(String[] f) {
        double la, lo;
        try { la = Double.parseDouble(f[1]); lo = Double.parseDouble(f[2]); }
        catch (Exception e) { return; }
        if (!Double.isFinite(la) || !Double.isFinite(lo)
                || la < -90 || la > 90 || lo < -180 || lo > 180) return;
        geracaoPosicao++; pararOuvintePosicao(); aguardandoPosicao = false;
        temPosicao = true; exemplo = false;
        centroLat = la; centroLon = lo;
        centroNome = f[0] == null || f[0].isEmpty() ? "lugar" : f[0];
        centroEhLugar = true;
        salvarLugarAtual();
        notaCentroPais = ""; notaCentroCapital = ""; notaCentroGrande = false;
        notaPaisNomes = null; notaCapitalNomes = null;
        geracaoBusca++;
        avioes.clear(); selecionado = null; limiteCartoes = CARTOES_POR_JANELA;
        ultimaBuscaBoaEm = 0; ultimoErro = ""; falhasSeguidas = 0;
        fonteUltimaBoa = "—"; fonteUltimaBoaIdx = -1; raioUltimaBoa = -1;
        proximaTentativaEm = 0;
        painelAberto = false;
        if (painelMais != null) painelMais.setVisibility(View.GONE);
        aplicarIdioma(); desenharLista(); mostrarDetalhe();
        if (mapa != null) mapa.invalidate();
        atualizarStatus();
        buscarInterno(BUSCA_FORCAR);
    }
    void atualizarPainelMais() {
        if (textoCeuAgora == null) return;
        if (btnSalvarFavorito != null) btnSalvarFavorito.setText(
            tr("⭐ Salvar lugar atual nos favoritos","⭐ Save current place as favorite","⭐ Guardar lugar actual en favoritos"));
        if (tituloFavoritos != null) tituloFavoritos.setText(
            tr("⭐ Favoritos","⭐ Favorites","⭐ Favoritos"));
        if (listaFavoritos != null) {
            java.util.List<String[]> favs = lerFavoritos();
            StringBuilder ass = new StringBuilder();
            // Assinatura com coordenadas: mesmo nome, lugar diferente
            // redesenha (botao nao aponta pro favorito velho).
            for (String[] f : favs)
                ass.append(f[0]).append('|').append(f[1]).append('|').append(f[2]).append(';');
            ass.append('#').append(idioma);
            if (!ass.toString().equals(assinaturaFavoritos)) {
            assinaturaFavoritos = ass.toString();
            listaFavoritos.removeAllViews();
            if (favs.isEmpty()) {
                listaFavoritos.addView(texto(tr("Nenhum favorito ainda. Busque um lugar e salve.","No favorites yet. Search a place and save it.","Sin favoritos aún. Busca un lugar y guárdalo."),
                    14, Color.parseColor("#94A3B8"), false));
            }
            for (int i = 0; i < favs.size(); i++) {
                final String[] f = favs.get(i);
                final int idx = i;
                LinearLayout linhaFav = linha();
                Botao b = botao("⭐ " + f[0], v -> aplicarFavorito(f));
                padrao(b, 1f);
                Botao x = botao("✕", v -> {
                    java.util.List<String[]> atuais = lerFavoritos();
                    if (idx < atuais.size()) atuais.remove(idx);
                    salvarFavoritos(atuais);
                    atualizarPainelMais();
                });
                { LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(52), dp(44));
                  pp.setMargins(dp(2), dp(2), dp(2), dp(2)); x.setLayoutParams(pp); }
                linhaFav.addView(b); linhaFav.addView(x);
                listaFavoritos.addView(linhaFav);
            }
            }
        }
        int voando = 0, solo = 0, militares = 0;
        Aviao maisAlto = null, maisRapido = null;
        Map<String,Integer> companhias = new HashMap<>();
        for (Aviao a : avioes) {
            if (a.solo) solo++; else voando++;
            if (a.militar) militares++;
            if (!a.solo && a.altM >= 0 && (maisAlto == null || a.altM > maisAlto.altM)) maisAlto = a;
            if (a.velKmh >= 0 && (maisRapido == null || a.velKmh > maisRapido.velKmh)) maisRapido = a;
            String comp = companhia(a.voo);
            if (!comp.isEmpty()) companhias.put(comp, companhias.getOrDefault(comp, 0) + 1);
        }
        StringBuilder ceu = new StringBuilder();
        ceu.append(tr("☁️ Céu agora: ","☁️ Sky now: ","☁️ Cielo ahora: "))
           .append(voando).append(tr(" voando, "," flying, "," volando, "))
           .append(solo).append(tr(" no solo"," on ground"," en tierra"));
        if (militares > 0) ceu.append(" • ").append(militares)
            .append(tr(" militar(es)"," military"," militar(es)"));
        if (maisAlto != null) ceu.append("\n").append(tr("Mais alto: ","Highest: ","Más alto: "))
            .append(nomeVoo(maisAlto)).append(" ").append(fmt(maisAlto.altM, 0)).append(" m");
        if (maisRapido != null) ceu.append("\n").append(tr("Mais rápido: ","Fastest: ","Más rápido: "))
            .append(nomeVoo(maisRapido)).append(" ").append(fmt(maisRapido.velKmh, 0)).append(" km/h");
        if (!companhias.isEmpty()) {
            java.util.List<Map.Entry<String,Integer>> top = new ArrayList<>(companhias.entrySet());
            Collections.sort(top, (x, y) -> Integer.compare(y.getValue(), x.getValue()));
            ceu.append("\n").append(tr("Companhias: ","Airlines: ","Aerolíneas: "));
            for (int i = 0; i < Math.min(3, top.size()); i++) {
                if (i > 0) ceu.append(", ");
                ceu.append(top.get(i).getKey()).append(" (").append(top.get(i).getValue()).append(")");
            }
        }
        setTextoSeMudou(textoCeuAgora, ceu.toString());
        StringBuilder saude = new StringBuilder();
        saude.append(tr("📡 Fontes: ","📡 Sources: ","📡 Fuentes: "));
        if (fonteUltimaBoaIdx >= 0 && ultimaBuscaBoaEm > 0) {
            long seg = Math.max(0, (System.currentTimeMillis() - ultimaBuscaBoaEm) / 1000);
            saude.append(tr("último dado bom da ","last good data from ","último dato bueno de "))
                 .append(NOME_FONTE[fonteUltimaBoaIdx]).append(tr(" há ",", "," hace "))
                 .append(seg).append(" s");
        } else saude.append(tr("ainda sem dado bom","no good data yet","aún sin dato bueno"));
        long agora = System.currentTimeMillis();
        for (int i = 0; i < 3; i++) {
            if (fonteFalhouEm[i] > 0) {
                long resta = (PAUSA_FONTE_MS[i] - (agora - fonteFalhouEm[i])) / 1000;
                if (resta > 0) saude.append("\n").append(NOME_FONTE[i])
                    .append(tr(" descansando por limite, volta em "," resting (limit), back in "," descansando por límite, vuelve en "))
                    .append(resta).append(" s");
            }
        }
        saude.append("\n").append(tr("Próxima fonte da rotação: ","Next source: ","Próxima fuente: "))
             .append(NOME_FONTE[proximaFonte])
             .append(tr(" • dado novo a cada 10s"," • new data every 10s"," • datos nuevos cada 10s"));
        setTextoSeMudou(textoSaudeFontes, saude.toString());
    }
    void atualizarCoresLista() {
        int naJanela = Math.min(limiteCartoes, avioes.size());
        for (int i = 0; i < naJanela; i++) {
            Aviao a = avioes.get(i);
            TextView t = cartoesLista.get(a.chave());
            if (t == null) continue;
            int corFundo = a == selecionado ? Color.parseColor("#1E3A5F") : Color.parseColor("#0F2242");
            int corTexto = a == selecionado ? Color.WHITE : Color.parseColor("#E2E8F0");
            if (!Integer.valueOf(corFundo).equals(t.getTag())) {
                t.setBackgroundColor(corFundo);
                t.setTextColor(corTexto);
                t.setTag(corFundo);
            }
        }
    }

    void selecionar(Aviao a) { selecionar(a, mapa); }
    void selecionar(Aviao a, View ancora) {
        // 2.32 (pedido de quem usa): primeiro toque seleciona e abre
        // o painel uma vez; tocar no MESMO avião de novo desmarca e
        // fecha o painel, no radar e na lista. O botão Fechar é o
        // caminho que só fecha o painel mantendo a seleção; depois
        // de fechar, tocar no selecionado também desmarca (não
        // reabre). Tela principal nunca rola pra mostrar detalhe.
        if (a == selecionado) {
            selecionado = null;
            painelInfoAberto = false;
            atualizarCoresLista();
            if (mapa != null) mapa.invalidate();
            mostrarDetalhe();
            return;
        } else {
            selecionado = a;
            painelInfoAberto = true;
            if (painelInfoScroll != null) painelInfoScroll.scrollTo(0, 0);
        }
        if (selecionado != null && !exemplo) {
            prepararRotas();
            prepararIdentidade(selecionado);
            prepararClima(selecionado);
        }
        atualizarCoresLista();
        if (mapa != null) mapa.invalidate();
        mostrarDetalhe();
        // Painel mora na caixa do radar: vindo da lista, rola suave
        // ate ele aparecer inteiro (sem mudar tamanho de nada).
        if (painelInfoAberto && caixaRadarRef != null && scrollPrincipal != null) {
            caixaRadarRef.post(() -> {
                try {
                    int[] loc = new int[2]; caixaRadarRef.getLocationOnScreen(loc);
                    int[] locS = new int[2]; scrollPrincipal.getLocationOnScreen(locS);
                    if (loc[1] < locS[1] || loc[1] + caixaRadarRef.getHeight() > locS[1] + scrollPrincipal.getHeight())
                        scrollPrincipal.smoothScrollTo(0, Math.max(0, caixaRadarRef.getTop() - dp(8)));
                } catch (Throwable t) { /* painel continua aberto */ }
            });
        }
    }

    // Faixas de altura em português simples, combinando com o número:
    // 762 m é baixo, não "bem alto no céu".
    String textoAltura(Aviao a) {
        if (a.solo || a.altM < 0) return "";
        if (a.altM <= 300) return tr(", bem baixo, perto do horizonte",", very low, near the horizon",", muy bajo, cerca del horizonte");
        if (a.altM <= 1500) return tr(", baixo no céu",", low in the sky",", bajo en el cielo");
        if (a.altM <= 4000) return tr(", em altura média",", at medium altitude",", a altura media");
        if (a.altM <= 8000) return tr(", alto no céu",", high in the sky",", alto en el cielo");
        return tr(", bem alto no céu",", very high in the sky",", muy alto en el cielo");
    }

    // Painel (2.29): conteúdo reorganizado, tudo que já existia fica.
    // Título+rota no topo, silhueta+resumo, resto rolando por dentro.
    void mostrarDetalhe() {
        if (selecionado == null) {
            painelInfoAberto = false;
            if (painelInfo != null) painelInfo.setVisibility(View.GONE);
            if (btnBuscarVoo != null) btnBuscarVoo.setVisibility(View.GONE);
            return;
        }
        Aviao a = selecionado;
        if (painelInfo != null)
            painelInfo.setVisibility(painelInfoAberto ? View.VISIBLE : View.GONE);
        // Rolando o painel: nao remontar texto no meio (sobrepunha
        // duplicado por instantes, video militar). Atualiza ao parar.
        if (painelInfoAberto && SystemClock.elapsedRealtime() - ultimoScrollPainelMs < 300
                && painelInfoScroll != null && painelInfoScroll.getScrollY() > 0
                && tituloPainel != null && tituloPainel.getText().length() > 0) {
            if (painelInfoScroll != null)
                painelInfoScroll.postDelayed(this::mostrarDetalhe, 350);
            return;
        }
        if (temPosicao) {
            double[] agora = a.latLonAgora();
            a.distKm = distanciaKm(centroLat, centroLon, agora[0], agora[1]);
            a.rumoDeMim = rumoGraus(centroLat, centroLon, agora[0], agora[1]);
        }
        if (painelInfo != null)
            painelInfo.setVisibility(painelInfoAberto ? View.VISIBLE : View.GONE);
        // Título: voo + companhia traduzida (ou militar)
        StringBuilder tit = new StringBuilder(nomeVoo(a));
        String comp = companhiaTraduzida(a.voo);
        if (!comp.isEmpty()) tit.append("  •  ").append(comp);
        else if (a.militar) tit.append("  •  ").append(
                tr("militar","military","militar"));
        setTextoSeMudou(tituloPainel, tit.toString());
        // Rota curta no topo quando achada
        String rotaTopo = "";
        if (a.rotaEstado == ROTA_ACHADA) rotaTopo = textoRotaAviao(a);
        setTextoSeMudou(rotaPainel, rotaTopo);
        if (rotaPainel != null)
            rotaPainel.setVisibility(rotaTopo.isEmpty() ? View.GONE : View.VISIBLE);
        // Silhueta + resumo ao lado
        int sil = categoriaSilhueta(a);
        if (silhuetaPainel != null) {
            silhuetaPainel.tipo = sil;
            silhuetaPainel.formato = formatoDoTipo(a.tipo == null ? "" : a.tipo.toUpperCase(Locale.ROOT).trim());
            silhuetaPainel.cor = a.solo ? 0xFF94A3B8
                    : a.militar ? 0xFFFB923C : 0xFF78C8FF;
            silhuetaPainel.setContentDescription(rotuloSilhueta(sil));
            silhuetaPainel.invalidate();
        }
        StringBuilder res = new StringBuilder();
        String mod = modeloTraduzido(a.tipo);
        // 2.32: modelo conhecido nunca vem com "tipo nao informado"
        // do lado. Rotulo so quando ele acrescenta (jato/helicoptero)
        // ou quando nao ha informacao nenhuma (generico honesto).
        if (!mod.isEmpty()) {
            res.append(mod);
            if (sil != SIL_GENERICO) res.append("  •  ").append(rotuloSilhueta(sil));
        } else if (!a.idTipo.isEmpty()) {
            res.append(a.idTipo);
            if (sil != SIL_GENERICO) res.append("  •  ").append(rotuloSilhueta(sil));
        } else if (a.identidadeEstado == 1) res.append(tr("procurando identidade…","looking up identity…","buscando identidad…"));
        else res.append(rotuloSilhueta(sil));
        if (!a.registro.isEmpty()) res.append("\n")
            .append(tr("Matrícula ","Registration ","Matrícula ")).append(a.registro);
        res.append("\n").append(fmt(a.distKm, a.distKm < 10 ? 1 : 0))
           .append(centroEhLugar
                   ? tr(" km do centro buscado"," km from the searched center"," km del centro buscado")
                   : tr(" km de você"," km from you"," km de ti"));
        if (a.solo) res.append("\n").append(tr("Está no solo.","On the ground.","Está en tierra."));
        else if (a.altM >= 0) {
            res.append("\n").append(tr("Altura ","Altitude ","Altura "))
               .append(fmt(a.altM, 0)).append(" m (")
               .append(fmt(a.altM / 0.3048, 0)).append(tr(" pés)"," ft)"," pies)"));
            String vert = textoVertical(a);
            if (!vert.isEmpty()) res.append("  •  ").append(vert);
        }
        if (a.velKmh >= 0) res.append("\n").append(fmt(a.velKmh, 0)).append(" km/h");
        setTextoSeMudou(resumoPainel, res.toString());

        // Resto rolável: piloto, onde olhar, identidade, rota, clima...
        StringBuilder s = new StringBuilder();
        // Onde olhar primeiro (2.30): visivel na primeira parte do
        // painel, sem precisar rolar pra achar.
        String olhar = textoOndeOlhar(a);
        if (!olhar.isEmpty()) s.append(olhar);
        String piloto = textoPiloto(a);
        if (!piloto.isEmpty()) { if (s.length() > 0) s.append("\n"); s.append(piloto); }
        if (a.militar) { if (s.length() > 0) s.append("\n"); s.append("\u2605 ")
            .append(tr("Avião militar (sinal público)","Military plane (public signal)","Avión militar (señal pública)")); }
        String tradDetalhe = traducaoCodigos(a);
        if (!tradDetalhe.isEmpty()) { if (s.length() > 0) s.append("\n"); s.append(tradDetalhe); }
        String ident = textoIdentidade(a);
        if (!ident.isEmpty()) s.append(ident.startsWith("\n") ? ident : "\n" + ident);
        String sq = textoSquawk(a);
        if (!sq.isEmpty()) s.append("\n").append(sq);
        if (a.rotaEstado == ROTA_ACHADA && !detalheRotaAviao(a).isEmpty()) {
            s.append(detalheRotaAviao(a));
        } else if (a.rotaEstado == ROTA_PROCURANDO) {
            s.append("\n🧭 ").append(tr("Procurando de onde saiu e pra onde vai…","Looking up where from / where to…","Buscando de dónde y a dónde…"));
        } else if (!exemplo && a.rotaIncompativel) {
            s.append("\n🧭 ").append(tr("Não achei uma rota que combine com onde ele está agora, então não mostro pra não enganar. Use o botão pra buscar esse voo.","No route matches where it is now, so I do not show one. Use the button to search this flight.","No encontré una ruta que coincida con dónde está ahora. Usa el botón para buscar este vuelo."));
        } else if (!exemplo && a.rotaEstado == ROTA_NAO_ACHADA) {
            s.append("\n🧭 ").append(tr("Não achei de onde saiu nem pra onde vai. Use o botão pra buscar na internet.","Route not found. Use the button to search online.","No encontré la ruta. Usa el botón para buscar en internet."));
        } else if (!exemplo && a.rotaEstado == ROTA_ERRO) {
            s.append("\n🧭 ").append(tr("Não consegui procurar a rota agora. Use o botão pra buscar na internet.","Could not look up the route now. Use the button to search online.","No pude buscar la ruta ahora. Usa el botón para buscar en internet."));
        } else if (!exemplo && !vooElegivelParaRota(a)) {
            s.append("\n🧭 ").append(tr("Esse parece avião particular, helicóptero ou voo sem número de companhia, então não tem rota na fonte pública. Use o botão pra buscar pela matrícula.","This looks like a private plane, helicopter or flight without an airline number, so no route in the public source. Use the button to search by registration.","Parece avión privado, helicóptero o vuelo sin número de aerolínea, sin ruta en la fuente pública. Usa el botón para buscar por matrícula."));
        }
        if (!exemplo && a.vistoEmMs > 0
                && System.currentTimeMillis() - a.vistoEmMs > 25000)
            s.append("\n📡 ").append(tr("Sinal fraco agora: mostrando a última posição que chegou.","Weak signal now: showing the last position received.","Señal débil ahora: mostrando la última posición recibida."));
        s.append(textoClima(a));
        setTextoSeMudou(detalhe, s.toString());
        if (btnBuscarVoo != null)
            btnBuscarVoo.setVisibility(!exemplo && a.rotaEstado != ROTA_ACHADA
                    ? View.VISIBLE : View.GONE);
        if (btnFecharPainel != null)
            btnFecharPainel.setText(tr("Fechar","Close","Cerrar"));
        atualizarIndicadorRole();
        if (painelInfoScroll != null)
            painelInfoScroll.post(this::atualizarIndicadorRole);
    }

    // "O que o piloto selecionou" + ar lá em cima (2.29). Só linha
    // com dado presente; temperatura/vento são calculados pela fonte.
    String textoPiloto(Aviao a) {
        StringBuilder s = new StringBuilder();
        if (Double.isFinite(a.navAltM)) {
            s.append("🎛️ ").append(tr("Piloto selecionou ","Pilot selected ","El piloto seleccionó "))
             .append(fmt(a.navAltM, 0)).append(" m");
            if (a.altM >= 0) {
                double dif = a.navAltM - a.altM;
                if (dif > 150) s.append(tr(" — vai subir mais"," — will climb more"," — va a subir más"));
                else if (dif < -150) s.append(tr(" — vai descer"," — will descend"," — va a bajar"));
                else s.append(tr(" — está nessa altura"," — it is at that altitude"," — está a esa altura"));
            }
        }
        if (Double.isFinite(a.navRumo)) {
            if (s.length() > 0) s.append("\n");
            s.append("🧭 ").append(tr("Rumo selecionado: ","Selected heading: ","Rumbo seleccionado: "))
             .append(cardeal(a.navRumo)).append(" (").append(siglaCardeal(a.navRumo)).append(")");
        }
        String modos = textoModosPiloto(a.navModos);
        if (!modos.isEmpty()) {
            if (s.length() > 0) s.append("\n");
            s.append("🤖 ").append(tr("Piloto automático: ","Autopilot: ","Piloto automático: ")).append(modos);
        }
        if (Double.isFinite(a.tasKmh) || Double.isFinite(a.iasKmh)
                || Double.isFinite(a.mach)) {
            if (s.length() > 0) s.append("\n");
            s.append("💨 ");
            boolean primeiro = true;
            if (Double.isFinite(a.tasKmh)) {
                s.append(tr("velocidade no ar ","airspeed ","velocidad en el aire "))
                 .append(fmt(a.tasKmh, 0)).append(" km/h"); primeiro = false;
            }
            if (Double.isFinite(a.mach) && a.mach >= 0.3) {
                if (!primeiro) s.append("  •  ");
                s.append("Mach ").append(fmt(a.mach, 2)); primeiro = false;
            }
            if (Double.isFinite(a.iasKmh) && !Double.isFinite(a.tasKmh)) {
                if (!primeiro) s.append("  •  ");
                s.append(tr("velocidade indicada ","indicated speed ","velocidad indicada "))
                 .append(fmt(a.iasKmh, 0)).append(" km/h");
            }
        }
        if (Double.isFinite(a.oatC)) {
            if (s.length() > 0) s.append("\n");
            s.append("🌡️ ").append(tr("Lá fora ","Outside ","Afuera "))
             .append(fmt(a.oatC, 0)).append(" °C")
             .append(tr(" (calculado pela fonte)"," (calculated by the source)"," (calculado por la fuente)"));
        }
        if (Double.isFinite(a.ventoKmh) && a.ventoKmh >= 5
                && Double.isFinite(a.ventoDir) && a.rumo >= 0) {
            // Vento vem DE uma direção; compara com o rumo do avião.
            double paraOnde = (a.ventoDir + 180) % 360;
            double dif = Math.abs(((paraOnde - a.rumo + 540) % 360) - 180);
            if (s.length() > 0) s.append("\n");
            s.append("🍃 ");
            if (dif <= 45) s.append(tr("Vento de cauda empurrando a ","Tailwind pushing at ","Viento de cola empujando a "));
            else if (dif >= 135) s.append(tr("Vento de frente segurando a ","Headwind holding at ","Viento de frente frenando a "));
            else s.append(tr("Vento de lado a ","Crosswind at ","Viento de lado a "));
            s.append(fmt(a.ventoKmh, 0)).append(" km/h")
             .append(tr(" (calculado pela fonte)"," (calculated by the source)"," (calculado por la fuente)"));
        }
        return s.toString();
    }
    String textoModosPiloto(String modos) {
        if (modos == null || modos.isEmpty()) return "";
        java.util.List<String> partes = new ArrayList<>();
        for (String m : modos.split(",")) {
            switch (m.trim().toLowerCase(Locale.ROOT)) {
                case "autopilot": partes.add(tr("ligado","on","activado")); break;
                case "vnav": partes.add(tr("subida/descida automática","auto climb/descent","subida/bajada automática")); break;
                case "althold": partes.add(tr("segurando altura","holding altitude","manteniendo altura")); break;
                case "approach": partes.add(tr("aproximação pra pousar","approach to land","aproximación para aterrizar")); break;
                case "lnav": partes.add(tr("seguindo a rota","following the route","siguiendo la ruta")); break;
                case "tcas": partes.add(tr("alerta de tráfego ligado","traffic alert on","alerta de tráfico activada")); break;
                default: break; // modo desconhecido nao vira chute
            }
        }
        return String.join(", ", partes);
    }
    // "Onde olhar no céu" (2.29): só com a posição da pessoa (centro
    // buscado não é onde ela está). Aproximado, sem câmera.
    String textoOndeOlhar(Aviao a) {
        // Centro buscado nao e onde a pessoa esta: explica em vez de
        // sumir sem explicacao, sem inventar direcao (2.30).
        // 2.33: em lugar buscado/outro pais a linha some (confundia);
        // so aparece na minha posicao, onde da pra olhar de verdade.
        if (centroEhLugar || !temPosicao) return "";
        StringBuilder s = new StringBuilder();
        s.append("👀 ").append(tr("Olhe para o ","Look to the ","Mira hacia el "))
         .append(cardeal(a.rumoDeMim).toLowerCase(Locale.ROOT))
         .append(" (").append(siglaCardeal(a.rumoDeMim)).append(")");
        if (a.solo) {
            s.append(tr(", no solo, a ",", on the ground, "," , en tierra, a "))
             .append(fmt(a.distKm, 1)).append(tr(" km daqui (aproximado)."," km from here (approx.)."," km de aquí (aproximado)."));
            return s.toString();
        }
        if (a.altM >= 0 && a.distKm > 0.05) {
            double graus = Math.toDegrees(Math.atan2(a.altM, a.distKm * 1000.0));
            // Grau so na conta interna: na tela, palavra simples.
            s.append(", ").append(fraseAlturaCeu(graus))
             .append(tr(", a ",", "," , a ")).append(fmt(a.distKm, 1))
             .append(tr(" km daqui (aproximado)."," km from here (approx.)."," km de aquí (aproximado)."));
        } else {
            s.append(tr(", a ",", "," , a ")).append(fmt(a.distKm, 1))
             .append(tr(" km daqui (aproximado)."," km from here (approx.)."," km de aquí (aproximado)."));
        }
        return s.toString();
    }
    String fraseAlturaCeu(double graus) {
        if (graus < 12) return tr("baixinho, perto do horizonte","low, near the horizon","bajito, cerca del horizonte");
        if (graus < 35) return tr("no meio do céu","in the middle of the sky","en el medio del cielo");
        if (graus < 65) return tr("bem alto no céu","high in the sky","bien alto en el cielo");
        return tr("quase no topo do céu","almost at the top of the sky","casi en lo alto del cielo");
    }

    void buscarVooNaInternet() {
        if (selecionado == null) return;
        Aviao a = selecionado;
        String termo = vooElegivelParaRota(a)
                ? a.voo + tr(" voo origem destino"," flight origin destination"," vuelo origen destino")
                : (!a.registro.isEmpty() ? a.registro : a.voo) + tr(" avião"," plane"," avión");
        try {
            String q = URLEncoder.encode(termo, "UTF-8");
            Intent i = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/search?q=" + q));
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, tr("Não consegui abrir a busca agora.","Could not open search now.","No pude abrir la búsqueda ahora."), Toast.LENGTH_LONG).show();
        }
    }

    void compartilhar() {
        if (!temPosicao && !exemplo) {
            Toast.makeText(this, tr("Toque em 📍 Minha posição primeiro.","Tap 📍 My position first.","Toca 📍 Mi posición primero."), Toast.LENGTH_LONG).show();
            return;
        }
        StringBuilder s = new StringBuilder();
        s.append(tr("✈️ Aviões perto de ","✈️ Planes near ","✈️ Aviones cerca de ")).append(centroNomeExibido())
         .append(tr(" (raio "," (radius "," (radio ")).append(raioKm).append(" km) — Kevin Avião\n");
        if (avioes.isEmpty()) s.append(tr("Nenhum avião transmitindo agora.","No plane transmitting now.","Ningún avión transmitiendo ahora."));
        int limiteShare = Math.min(avioes.size(), 50);
        for (int i = 0; i < limiteShare; i++)
            s.append("\n").append(linhaAviao(avioes.get(i))).append("\n");
        if (avioes.size() > limiteShare)
            s.append(tr("\n…e mais ","\n…and ","\n…y "))
             .append(avioes.size() - limiteShare)
             .append(tr(" aviões."," more planes."," aviones más."));
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, s.toString());
            startActivity(Intent.createChooser(i, tr("Compartilhar aviões","Share planes","Compartir aviones")));
        } catch (Throwable t) {
            Toast.makeText(this, tr("Não consegui abrir o compartilhar agora.","Could not open sharing now.","No pude abrir compartir ahora."), Toast.LENGTH_LONG).show();
        }
    }

    boolean temPermissaoLocalizacao() {
        try {
            return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) { return false; }
    }
    void minhaPosicao() {
        try {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                aguardandoPosicao = true;
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, 7);
                return;
            }
            usarLocalizacao();
        } catch (Throwable t) {
            semLocalizacao(tr("Não consegui pedir a localização agora. Toque em 📍 Minha posição de novo.","Could not ask for location now. Tap 📍 My position again.","No pude pedir la ubicación ahora. Toca 📍 Mi posición otra vez."));
        }
    }
    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        try {
            if (req != 7) return;
            boolean concedida = false;
            if (res != null) for (int r : res)
                if (r == PackageManager.PERMISSION_GRANTED) concedida = true;
            if (concedida) usarLocalizacao();
            else semLocalizacao(tr("Sem permissão de localização não dá para mostrar os aviões perto de você. Toque em 📍 Minha posição e permita a localização.","Without location permission I cannot show planes near you. Tap 📍 My position and allow location.","Sin permiso de ubicación no puedo mostrar aviones cerca de ti. Toca 📍 Mi posición y permite la ubicación."));
        } catch (Throwable t) { /* permissao estranha nao derruba */ }
    }
    void semLocalizacao(String msg) {
        aguardandoPosicao = false;
        if (!temPosicao) {
            avioes.clear(); selecionado = null; limiteCartoes = CARTOES_POR_JANELA; exemplo = false;
            desenharLista();
            if (mapa != null) mapa.invalidate();
            mostrarDetalhe();
        }
        pedirLocalizacao(msg);
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }
    void usarLocalizacao() {
        // Geracao por pedido: toque duplo invalida o pedido anterior
        // (timeout/fix velho nao desliga nem sequestra o novo).
        final int geracao = ++geracaoPosicao;
        pararOuvintePosicao();
        aguardandoPosicao = true;
        mostrarStatus(tr("📍 Procurando sua posição…","📍 Finding your position…","📍 Buscando tu posición…"), "", "", "");
        try {
            LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
            Location melhor = null;
            for (String prov : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                try {
                    Location l = lm.getLastKnownLocation(prov);
                    if (l != null && (melhor == null || l.getTime() > melhor.getTime())) melhor = l;
                } catch (Exception ignored) {}
            }
            // Posicao velha guardada no aparelho pode ser de outro
            // lugar (viagem, casa de parente): so usa direto se for
            // recente e precisa. Senao pede fix novo; a velha so
            // entra como reserva se o GPS nao responder em 20 s.
            final Location reserva = melhor;
            long idadeMs = melhor == null ? Long.MAX_VALUE
                    : System.currentTimeMillis() - melhor.getTime();
            float precisao = melhor == null ? 99999f : melhor.getAccuracy();
            if (melhor != null && idadeMs >= 0 && idadeMs <= 5 * 60 * 1000
                    && precisao <= 5000f) { aplicarPosicao(melhor); return; }
            Toast.makeText(this, tr("Procurando sua posição…","Finding your position…","Buscando tu posición…"), Toast.LENGTH_SHORT).show();
            LocationListener ouvinte = new LocationListener() {
                public void onLocationChanged(Location l) {
                    if (geracao != geracaoPosicao) return; // pedido velho
                    aplicarPosicao(l); // desliga listener+timeout dentro
                }
                public void onProviderDisabled(String p) {}
                public void onProviderEnabled(String p) {}
                public void onStatusChanged(String p, int s, Bundle e) {}
            };
            ouvintePosicao = ouvinte;
            boolean pediu = false;
            for (String prov : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
                try {
                    if (lm.isProviderEnabled(prov)) {
                        lm.requestLocationUpdates(prov, 0, 0, ouvinte, Looper.getMainLooper());
                        pediu = true;
                    }
                } catch (Exception ignored) {}
            }
            if (!pediu) {
                ouvintePosicao = null;
                aguardandoPosicao = false;
                semLocalizacao(tr("A localização do aparelho está desligada. Ligue a localização e toque em 📍 Minha posição de novo.","Device location is off. Turn location on and tap 📍 My position again.","La ubicación del dispositivo está apagada. Actívala y toca 📍 Mi posición otra vez."));
                return;
            }
            timeoutPosicao = () -> {
                if (geracao != geracaoPosicao) return; // pedido velho
                // Timeout SEMPRE desliga o listener (antes, com lugar
                // buscado na tela, GPS ficava ligado pra sempre e o
                // fix tardio sequestrava o centro minutos depois).
                aguardandoPosicao = false;
                pararOuvintePosicao();
                if (reserva != null && reserva.getTime() > 0
                        && System.currentTimeMillis() - reserva.getTime() <= 30 * 60 * 1000L) {
                    aplicarPosicao(reserva);
                    return;
                }
                if (!temPosicao) {
                    pedirLocalizacao(tr("O GPS ainda não achou sua posição. Confira se a localização está ligada, chegue perto de uma janela e toque em 📍 Minha posição de novo.","GPS has not found your position yet. Check location is on, go near a window and tap 📍 My position again.","El GPS aún no encontró tu posición. Revisa que la ubicación esté activa, acércate a una ventana y toca 📍 Mi posición otra vez."));
                } else {
                    // Mantem o centro atual; nao sequestra nem apaga.
                    atualizarStatus();
                    Toast.makeText(this, tr("Não achei sua posição agora; mantive o centro atual.","Could not find your position now; kept the current center.","No encontré tu posición ahora; mantuve el centro actual."), Toast.LENGTH_LONG).show();
                }
            };
            handler.postDelayed(timeoutPosicao, 20000);
        } catch (SecurityException e) {
            aguardandoPosicao = false;
            pararOuvintePosicao();
            semLocalizacao(tr("Sem permissão de localização não dá para mostrar os aviões perto de você. Toque em 📍 Minha posição e permita a localização.","Without location permission I cannot show planes near you. Tap 📍 My position and allow location.","Sin permiso de ubicación no puedo mostrar aviones cerca de ti. Toca 📍 Mi posición y permite la ubicación."));
        } catch (Throwable t) {
            aguardandoPosicao = false;
            pararOuvintePosicao();
            semLocalizacao(tr("Não consegui pegar sua posição agora. Toque em 📍 Minha posição de novo.","Could not get your position now. Tap 📍 My position again.","No pude obtener tu posición ahora. Toca 📍 Mi posición otra vez."));
        }
    }
    void aplicarPosicao(Location l) {
        if (l == null || !centroValido(l.getLatitude(), l.getLongitude())) return;
        geracaoPosicao++; // fix tardio do mesmo pedido nao reaplica
        pararOuvintePosicao();
        aguardandoPosicao = false;
        temPosicao = true;
        centroLat = l.getLatitude(); centroLon = l.getLongitude();
        centroNome = "minha posição";
        centroEhLugar = false;
        salvarLugarAtual(); // limpa lugar salvo: posicao propria nao salva
        notaCentroPais = ""; notaCentroCapital = ""; notaCentroGrande = false;
        notaPaisNomes = null; notaCapitalNomes = null;
        exemplo = false;
        geracaoBusca++;
        // Reset igual ao lugar buscado: dado/status do centro anterior
        // nao se apresenta como se fosse do centro novo (P2-8).
        avioes.clear(); selecionado = null; limiteCartoes = CARTOES_POR_JANELA;
        ultimaBuscaBoaEm = 0; ultimoErro = ""; falhasSeguidas = 0;
        fonteUltimaBoa = "—"; fonteUltimaBoaIdx = -1; raioUltimaBoa = -1;
        proximaTentativaEm = 0;
        handler.removeCallbacks(buscaAgrupada);
        desenharLista(); mostrarDetalhe();
        if (mapa != null) mapa.invalidate();
        atualizarStatus();
        Toast.makeText(this, tr("Centro do mapa: sua posição (não fica salva).","Map center: your position (not saved).","Centro del mapa: tu posición (no se guarda)."), Toast.LENGTH_SHORT).show();
        buscarInterno(BUSCA_FORCAR);
    }

    // ---------- idioma, buscar lugar, versão ----------
    void trocarIdioma() {
        idioma = (idioma + 1) % 3;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("idioma", idioma).apply();
        limparSugestoes();
        aplicarIdioma();
        desenharLista(); mostrarDetalhe(); atualizarStatus();
        if (mapa != null) { mapa.invalidate(); mapa.requestLayout(); }
        if (centroEhLugar) atualizarNomeCentroIdioma();
    }
    String textoComoFunciona() {
        if (idioma == 1) return "\nHow it works and limits\n\n"
            + "• Live ADS-B data from public sources in rotation: OpenSky, adsb.lol and adsb.fi. New data every 10 seconds; if a source fails, the app says so, keeps the last good data and retries on its own — a failed search is never shown as “no planes”.\n"
            + "• Planes do not transmit origin/destination; “from / going to” is a probable route from public tables by flight number.\n"
            + "• Tap “More” to search a place anywhere in the world (type and tap the right suggestion). Searching a whole country puts the radar on its capital; pick a city for another place. Ground vehicles/towers (GND/TWR) are not shown as planes.\n"
            + "• Your position is not saved; only the search center is sent to the data source. Place search uses OpenStreetMap/Nominatim.\n"
            + "• Military planes get an orange badge when the public signal marks them; on a mission they may switch the signal off, so an empty radar does not mean an empty sky.\n"
            + "• Tapping a plane looks up its identity (type, owner, country) and destination airport weather; if not found, only the normal detail shows.\n"
            + "• For curiosity only. Not for navigation or flight safety.";
        if (idioma == 2) return "\nCómo funciona y límites\n\n"
            + "• Datos ADS-B en vivo de fuentes públicas en rotación: OpenSky, adsb.lol y adsb.fi. Datos nuevos cada 10 segundos; si una fuente falla, la app avisa, mantiene el último dato bueno y reintenta sola — una búsqueda fallida nunca se muestra como “sin aviones”.\n"
            + "• Los aviones no transmiten origen/destino; “salió de / va a” es una ruta probable de tablas públicas por número de vuelo.\n"
            + "• Toca “Más” para buscar un lugar en cualquier parte del mundo (escribe y toca la sugerencia correcta). Buscar un país entero pone el radar en su capital; elige una ciudad para otro lugar. Vehículos de tierra/torres (GND/TWR) no se muestran como aviones.\n"
            + "• Tu posición no se guarda; solo el centro de búsqueda se envía a la fuente. La búsqueda de lugares usa OpenStreetMap/Nominatim.\n"
            + "• El avión militar lleva sello naranja cuando la señal pública lo marca; en misión puede apagar la señal, radar vacío no es cielo vacío.\n"
            + "• Al tocar un avión se busca su identidad (tipo, dueño, país) y el clima del aeropuerto de destino; si no se encuentra, solo el detalle normal.\n"
            + "• Solo por curiosidad. No sirve para navegación ni seguridad de vuelo.";
        return "\nComo funciona e limites\n\n"
            + "• Os dados vêm de receptores ADS-B: o próprio avião transmite posição, altura e velocidade, e voluntários captam esse sinal.\n"
            + "• Fontes públicas sem chave, em rotação: OpenSky Network (https://opensky-network.org), adsb.lol (https://adsb.lol) e adsb.fi (https://adsb.fi), dado novo a cada 10segundos. Se uma falhar, o app avisa, mantém o último dado bom com o horário dele e tenta de novo sozinho; falha de busca nunca é mostrada como “nenhum avião”. Dados da adsb.fi para uso pessoal, sem fins comerciais, com crédito à adsb.fi.\n"
            + "• O avião não transmite origem nem destino. O “saiu de / indo pra” é rota provável pelo número do voo, de tabela pública (VRS standing data via adsb.lol; se não tiver, adsbdb). Se não tiver rota, use “Buscar voo na internet”.\n"
            + "• Toque em “Mais” pra buscar lugar em qualquer parte do mundo (digite e toque na sugestão certa, igual mapa). Buscar um país inteiro põe o radar na capital dele; escolha uma cidade pra outro lugar. Veículo de solo/torre (GND/TWR) não aparece como avião. Busca de lugar usa OpenStreetMap/Nominatim.\n"
            + "• Nada aparece até você tocar em “Minha posição” ou buscar um lugar. Sua posição não fica salva; só o centro da busca é enviado à fonte de dados.\n"
            + "• “Girar comigo” começa ligado: avião na sua frente aparece em cima do mapa. Toque pra desligar e deixar o Norte pra cima; o app lembra da escolha. A direção da bússola não é salva nem enviada.\n"
            + "• Avião militar aparece com selo laranja quando o sinal público marca militar; militar em missão pode desligar o sinal, então radar vazio não quer dizer céu vazio.\n"
            + "• Ao clicar num avião, o app procura identidade (tipo, dono, país) e clima do aeroporto de destino; quando não acha, mostra só o detalhe normal, sem inventar.\n"
            + "• Nem todo avião aparece: avião pequeno, helicóptero ou sem transmissor pode não entrar. É pra curiosidade, não serve pra navegação nem segurança de voo.";
    }
    void aplicarIdioma() {
        if (btnIdioma != null) btnIdioma.setText(idioma == 1 ? "🇺🇸 EN" : idioma == 2 ? "🇪🇸 ES" : "🇧🇷 PT");
        if (subtituloApp != null) subtituloApp.setText(tr(
            "Aviões ao vivo — de onde saiu e pra onde vai",
            "Live planes — where from and where to",
            "Aviones en vivo — de dónde y a dónde"));
        if (btnAtualizar != null) btnAtualizar.setText(tr("🔄 Atualizar","🔄 Refresh","🔄 Actualizar"));
        if (btnPausar != null) btnPausar.setText(pausado ? tr("▶ Continuar","▶ Resume","▶ Seguir") : tr("⏸ Pausar","⏸ Pause","⏸ Pausar"));
        if (btnCompartilhar != null) btnCompartilhar.setText(tr("📤 Enviar","📤 Share","📤 Enviar"));
        if (btnCompartilhar != null) btnCompartilhar.setContentDescription(tr("Compartilhar aviões","Share planes","Compartir aviones"));
        if (btnMais != null) btnMais.setText(painelAberto
            ? tr("⚙️ Fechar","⚙️ Close","⚙️ Cerrar") : tr("⚙️ Mais","⚙️ More","⚙️ Más"));
        if (rotuloRaio != null) rotuloRaio.setText(tr("Raio de busca:","Search radius:","Radio de búsqueda:"));
        if (btnMinhaPosicao != null) btnMinhaPosicao.setText(tr("📍 Minha posição","📍 My position","📍 Mi posición"));
        if (btnBuscarLugar != null) btnBuscarLugar.setText(tr("🔎 Buscar lugar","🔎 Search place","🔎 Buscar lugar"));
        if (campoLugar != null) campoLugar.setHint(tr("Cidade/aeroporto…","City/airport…","Ciudad/aeropuerto…"));
        if (btnBuscarVoo != null) btnBuscarVoo.setText(tr("🔎 Buscar voo na internet","🔎 Search flight online","🔎 Buscar vuelo en internet"));
        if (btnVersaoNova != null && !tagVersaoNova.isEmpty())
            btnVersaoNova.setText(tr("⬆️ Versão nova " + tagVersaoNova + " — baixar",
                "⬆️ New version " + tagVersaoNova + " — download",
                "⬆️ Versión nueva " + tagVersaoNova + " — descargar"));
        if (dicaMapa != null) dicaMapa.setText(tr(
            "Toque num avião do mapa ou da lista: o painel de informações abre por cima do radar. Fechar só fecha o painel e o avião continua selecionado na cor dele; tocar no mesmo avião de novo desmarca. O triângulo aponta pra onde ele está voando.",
            "Tap a plane on the radar or list: the info panel opens over the radar. Close only closes the panel and the plane stays selected in its own color; tapping the same plane again deselects it. The triangle points where it is flying.",
            "Toca un avión en el radar o la lista: el panel de información se abre sobre el radar. Cerrar solo cierra el panel y el avión sigue seleccionado en su color; tocar el mismo avión otra vez lo desmarca. El triángulo apunta hacia dónde vuela."));
        if (listaTitulo != null && !temPosicao)
            listaTitulo.setText(tr("Aviões por perto","Planes nearby","Aviones cerca"));
        if (comoFunciona != null) comoFunciona.setText(textoComoFunciona());
        atualizarBotaoGirar();
        if (btnFecharPainel != null)
            btnFecharPainel.setText(tr("Fechar","Close","Cerrar"));
        atualizarIndicadorRole();
        if (painelAberto) atualizarPainelMais();
    }
    // Aviso longo inteiro (2.32): Toast cortava e ficava por cima
    // da lista. Vai pra linha de aviso do status, que quebra em
    // varias linhas e nao sobrepoe nada; some sozinho depois.
    final Runnable limparAvisoTemporario = () -> {
        try { avisoTemporario = ""; atualizarStatus(); }
        catch (Throwable t) { /* segue */ }
    };
    void mostrarAvisoInteiro(String msg) {
        avisoTemporario = msg == null ? "" : msg;
        handler.removeCallbacks(limparAvisoTemporario);
        handler.postDelayed(limparAvisoTemporario, 9000);
        atualizarStatus();
    }
    void limparSugestoes() {
        if (sugestoesLugar != null) sugestoesLugar.removeAllViews();
    }
    // Campo limpo ao reabrir/aplicar (2.32): nada de "jamai"/"México"
    // velho nem texto rolado cortado a esquerda.
    void limparCampoBusca() {
        geracaoSugestoes++;
        handler.removeCallbacks(buscaSugestoesAgrupada);
        limparSugestoes();
        if (campoLugar != null) {
            preenchendoCampo = true;
            campoLugar.setText("");
            campoLugar.setSelection(0);
            campoLugar.scrollTo(0, 0);
            campoLugar.post(() -> { try { campoLugar.scrollTo(0, 0); } catch (Throwable t) {} });
            preenchendoCampo = false;
        }
        textoCampoRestaurar = "";
    }
    // Linha de aviso dentro da lista de sugestões (visível mesmo com o
    // teclado aberto, diferente de um Toast passageiro).
    TextView linhaSugestao(String textoLinha, boolean clicavel) {
        TextView t = texto(textoLinha, 14, Color.parseColor("#E2E8F0"), false);
        t.setPadding(dp(10), dp(10), dp(10), dp(10));
        t.setMinHeight(dp(52));
        t.setMaxLines(3);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(true);
        t.setLineSpacing(dp(2), 1.05f);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setBackgroundColor(Color.parseColor("#0F2242"));
        t.setClickable(clicavel); t.setFocusable(clicavel);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        pp.setMargins(0, dp(3), 0, dp(3));
        t.setLayoutParams(pp);
        return t;
    }
    void mostrarBuscandoLugar() {
        if (sugestoesLugar == null) return;
        limparSugestoes();
        sugestoesLugar.addView(linhaSugestao(tr("🔎 Buscando lugares…","🔎 Searching places…","🔎 Buscando lugares…"), false));
        rolarParaSugestoes();
    }
    // Traz o painel/sugestões pra cima do teclado.
    void rolarParaSugestoes() {
        if (scrollPrincipal == null || painelMais == null) return;
        scrollPrincipal.post(() -> {
            if (scrollPrincipal != null && painelMais != null)
                scrollPrincipal.smoothScrollTo(0, Math.max(0, painelMais.getTop() - dp(8)));
        });
    }
    // Tira CEP da sugestão: a base do mapa erra CEP (ex.: rua na Vila
    // Aricanduva veio 03507-010, o certo é 03504-000) e CEP errado
    // confunde. Rua, bairro, cidade e país já garantem o lugar.
    static String limparNomeLugar(String nome) {
        if (nome == null) return "";
        StringBuilder out = new StringBuilder();
        String[] partes = nome.split(",");
        for (int i = 0; i < partes.length; i++) {
            String t = partes[i].trim();
            // CEP com hífen sai sempre; número puro só sai se for o
            // penúltimo pedaço (CEP antes do país), pra não apagar
            // número da casa no começo do endereço.
            if (t.matches("\\d{4,5}-\\d{3,4}") || t.matches("\\d{8}")
                    || (t.matches("\\d{4,6}") && i >= partes.length - 2)) continue;
            if (out.length() > 0) out.append(", ");
            out.append(t);
        }
        return out.toString();
    }
    // Capital por código do país (ISO): buscar país inteiro caía no
    // meio do mato (Japão = 1 avião). Agora cai na capital.
    // formato: ISO|lat|lon|nome PT|nome EN|nome ES
    static final String CAPITAIS =
        "BR|-15.7939|-47.8828|Brasília|Brasilia|Brasilia;"
        + "AR|-34.6037|-58.3816|Buenos Aires|Buenos Aires|Buenos Aires;"
        + "CL|-33.4489|-70.6693|Santiago|Santiago|Santiago;"
        + "PE|-12.0464|-77.0428|Lima|Lima|Lima;"
        + "CO|4.7110|-74.0721|Bogotá|Bogota|Bogotá;"
        + "EC|-0.1807|-78.4678|Quito|Quito|Quito;"
        + "BO|-16.4897|-68.1193|La Paz|La Paz|La Paz;"
        + "PY|-25.2637|-57.5759|Assunção|Asuncion|Asunción;"
        + "UY|-34.9011|-56.1645|Montevidéu|Montevideo|Montevideo;"
        + "VE|10.4806|-66.9036|Caracas|Caracas|Caracas;"
        + "MX|19.4326|-99.1332|Cidade do México|Mexico City|Ciudad de México;"
        + "US|38.9072|-77.0369|Washington|Washington|Washington;"
        + "CA|45.4215|-75.6972|Ottawa|Ottawa|Ottawa;"
        + "PA|8.9824|-79.5199|Cidade do Panamá|Panama City|Ciudad de Panamá;"
        + "CR|9.9281|-84.0907|São José|San Jose|San José;"
        + "CU|23.1136|-82.3666|Havana|Havana|La Habana;"
        + "DO|18.4861|-69.9312|São Domingos|Santo Domingo|Santo Domingo;"
        + "GT|14.6349|-90.5069|Cidade da Guatemala|Guatemala City|Ciudad de Guatemala;"
        + "PT|38.7223|-9.1393|Lisboa|Lisbon|Lisboa;"
        + "ES|40.4168|-3.7038|Madri|Madrid|Madrid;"
        + "FR|48.8566|2.3522|Paris|Paris|París;"
        + "IT|41.9028|12.4964|Roma|Rome|Roma;"
        + "DE|52.5200|13.4050|Berlim|Berlin|Berlín;"
        + "GB|51.5074|-0.1278|Londres|London|Londres;"
        + "IE|53.3498|-6.2603|Dublin|Dublin|Dublín;"
        + "NL|52.3676|4.9041|Amsterdã|Amsterdam|Ámsterdam;"
        + "BE|50.8503|4.3517|Bruxelas|Brussels|Bruselas;"
        + "CH|46.9480|7.4474|Berna|Bern|Berna;"
        + "AT|48.2082|16.3738|Viena|Vienna|Viena;"
        + "DK|55.6761|12.5683|Copenhague|Copenhagen|Copenhague;"
        + "NO|59.9139|10.7522|Oslo|Oslo|Oslo;"
        + "SE|59.3293|18.0686|Estocolmo|Stockholm|Estocolmo;"
        + "FI|60.1699|24.9384|Helsinque|Helsinki|Helsinki;"
        + "PL|52.2297|21.0122|Varsóvia|Warsaw|Varsovia;"
        + "CZ|50.0755|14.4378|Praga|Prague|Praga;"
        + "HU|47.4979|19.0402|Budapeste|Budapest|Budapest;"
        + "RO|44.4268|26.1025|Bucareste|Bucharest|Bucarest;"
        + "BG|42.6977|23.3219|Sófia|Sofia|Sofía;"
        + "GR|37.9838|23.7275|Atenas|Athens|Atenas;"
        + "TR|39.9334|32.8597|Ancara|Ankara|Ankara;"
        + "RU|55.7558|37.6173|Moscou|Moscow|Moscú;"
        + "UA|50.4501|30.5234|Kiev|Kyiv|Kiev;"
        + "AE|24.4539|54.3773|Abu Dhabi|Abu Dhabi|Abu Dabi;"
        + "QA|25.2854|51.5310|Doha|Doha|Doha;"
        + "SA|24.7136|46.6753|Riade|Riyadh|Riad;"
        + "IL|31.7683|35.2137|Jerusalém|Jerusalem|Jerusalén;"
        + "EG|30.0444|31.2357|Cairo|Cairo|El Cairo;"
        + "MA|33.9716|-6.8498|Rabat|Rabat|Rabat;"
        + "DZ|36.7538|3.0588|Argel|Algiers|Argel;"
        + "TN|36.8065|10.1815|Túnis|Tunis|Túnez;"
        + "AO|-8.8390|13.2894|Luanda|Luanda|Luanda;"
        + "MZ|-25.9692|32.5732|Maputo|Maputo|Maputo;"
        + "ZA|-25.7479|28.2293|Pretória|Pretoria|Pretoria;"
        + "NG|9.0765|7.3986|Abuja|Abuja|Abuya;"
        + "KE|-1.2921|36.8219|Nairóbi|Nairobi|Nairobi;"
        + "ET|8.9806|38.7578|Adis Abeba|Addis Ababa|Adís Abeba;"
        + "GH|5.6037|-0.1870|Acra|Accra|Acra;"
        + "SN|14.7167|-17.4677|Dacar|Dakar|Dakar;"
        + "JP|35.6762|139.6503|Tóquio|Tokyo|Tokio;"
        + "KR|37.5665|126.9780|Seul|Seoul|Seúl;"
        + "CN|39.9042|116.4074|Pequim|Beijing|Pekín;"
        + "HK|22.3293|114.1694|Hong Kong|Hong Kong|Hong Kong;"
        + "TW|25.0330|121.5654|Taipei|Taipei|Taipéi;"
        + "TH|13.7563|100.5018|Bangkok|Bangkok|Bangkok;"
        + "VN|21.0278|105.8342|Hanói|Hanoi|Hanói;"
        + "MY|3.1390|101.6869|Kuala Lumpur|Kuala Lumpur|Kuala Lumpur;"
        + "SG|1.3521|103.8198|Singapura|Singapore|Singapur;"
        + "ID|-6.2088|106.8456|Jacarta|Jakarta|Yakarta;"
        + "PH|14.5995|120.9842|Manila|Manila|Manila;"
        + "IN|28.6139|77.2090|Nova Délhi|New Delhi|Nueva Delhi;"
        + "PK|33.7294|73.0931|Islamabad|Islamabad|Islamabad;"
        + "LK|6.9271|79.8612|Colombo|Colombo|Colombo;"
        + "BD|23.8103|90.4125|Daca|Dhaka|Daca;"
        + "NP|27.7172|85.3240|Catmandu|Kathmandu|Katmandú;"
        + "AU|-35.2809|149.1300|Camberra|Canberra|Camberra;"
        + "IS|64.1466|-21.9426|Reiquiavique|Reykjavik|Reikiavik;"
        + "HR|45.8150|15.9819|Zagrebe|Zagreb|Zagreb;"
        + "RS|44.8176|20.4633|Belgrado|Belgrade|Belgrado;"
        + "HN|14.0818|-87.2068|Tegucigalpa|Tegucigalpa|Tegucigalpa;"
        + "NI|12.1150|-86.2362|Manágua|Managua|Managua;"
        + "JM|17.9712|-76.7936|Kingston|Kingston|Kingston;"
        + "HT|18.5944|-72.3074|Porto Príncipe|Port-au-Prince|Puerto Príncipe;"
        + "AF|34.5553|69.2075|Cabul|Kabul|Kabul;"
        + "IQ|33.3152|44.3661|Bagdá|Baghdad|Bagdad;"
        + "IR|35.6892|51.3890|Teerã|Tehran|Teherán;"
        + "SY|33.5138|36.2765|Damasco|Damascus|Damasco;"
        + "LB|33.8938|35.5016|Beirute|Beirut|Beirut;"
        + "JO|31.9454|35.9284|Amã|Amman|Amán;"
        + "YE|15.3694|44.1910|Sanaa|Sanaa|Saná;"
        + "OM|23.5880|58.3829|Mascate|Muscat|Mascate;"
        + "KW|29.3759|47.9774|Cidade do Kuwait|Kuwait City|Ciudad de Kuwait;"
        + "BH|26.2285|50.5860|Manama|Manama|Manama;"
        + "CY|35.1856|33.3823|Nicósia|Nicosia|Nicosia;"
        + "MT|35.8989|14.5146|Valeta|Valletta|La Valeta;"
        + "LU|49.6116|6.1319|Luxemburgo|Luxembourg|Luxemburgo;"
        + "SK|48.1486|17.1077|Bratislava|Bratislava|Bratislava;"
        + "SI|46.0569|14.5058|Liubliana|Ljubljana|Liubliana;"
        + "EE|59.4370|24.7536|Talim|Tallinn|Tallin;"
        + "LV|56.9496|24.1052|Riga|Riga|Riga;"
        + "LT|54.6872|25.2797|Vilnius|Vilnius|Vilna;"
        + "BY|53.9006|27.5590|Minsk|Minsk|Minsk;"
        + "MD|47.0105|28.8638|Quixinau|Chisinau|Chisináu;"
        + "AL|41.3275|19.8187|Tirana|Tirana|Tirana;"
        + "ME|42.4304|19.2594|Podgorica|Podgorica|Podgorica;"
        + "MK|41.9981|21.4254|Escópia|Skopje|Skopie;"
        + "BA|43.8563|18.4131|Sarajevo|Sarajevo|Sarajevo;"
        + "GE|41.7151|44.8271|Tbilisi|Tbilisi|Tiflis;"
        + "AM|40.1872|44.5152|Erevã|Yerevan|Ereván;"
        + "AZ|40.4093|49.8671|Baku|Baku|Bakú;"
        + "KZ|51.1694|71.4491|Astana|Astana|Astaná;"
        + "UZ|41.2995|69.2401|Tasquente|Tashkent|Taskent;"
        + "TM|37.9601|58.3261|Asgabate|Ashgabat|Asjabad;"
        + "KG|42.8746|74.5698|Bisqueque|Bishkek|Biskek;"
        + "TJ|38.5598|68.7870|Duxambé|Dushanbe|Dusambé;"
        + "MM|19.7633|96.0785|Nepiedó|Naypyidaw|Naipyidó;"
        + "KH|11.5449|104.8922|Phnom Penh|Phnom Penh|Nom Pen;"
        + "LA|17.9757|102.6331|Vienciana|Vientiane|Vientián;"
        + "TL|-8.5586|125.5736|Díli|Dili|Dili;"
        + "PG|-9.4438|147.1803|Porto Moresby|Port Moresby|Puerto Moresby;"
        + "FJ|-18.1248|178.4501|Suva|Suva|Suva;"
        + "BS|25.0443|-77.3504|Nassau|Nassau|Nasáu;"
        + "BB|13.0969|-59.6145|Bridgetown|Bridgetown|Bridgetown;"
        + "TT|10.6549|-61.5019|Porto da Espanha|Port of Spain|Puerto España;"
        + "GY|6.8013|-58.1551|Georgetown|Georgetown|Georgetown;"
        + "SR|5.8520|-55.2038|Paramaribo|Paramaribo|Paramaribo;"
        + "TZ|-6.1630|35.7516|Dodoma|Dodoma|Dodoma;"
        + "UG|0.3476|32.5825|Kampala|Kampala|Kampala;"
        + "RW|-1.9403|30.0619|Kigali|Kigali|Kigali;"
        + "CD|-4.4419|15.2663|Quinxasa|Kinshasa|Kinsasa;"
        + "CG|-4.2634|15.2429|Brazzaville|Brazzaville|Brazzaville;"
        + "CM|3.8480|11.5021|Iaundé|Yaounde|Yaundé;"
        + "LY|32.8966|13.1938|Trípoli|Tripoli|Trípoli;"
        + "SD|15.5007|32.5599|Cartum|Khartoum|Jartum;"
        + "SO|2.0469|45.3182|Mogadíscio|Mogadishu|Mogadiscio;"
        + "ZM|-15.3875|28.3228|Lusaka|Lusaka|Lusaka;"
        + "ZW|-17.8252|31.0335|Harare|Harare|Harare;"
        + "BW|-24.6282|25.9231|Gaborone|Gaborone|Gaborone;"
        + "NA|-22.5609|17.0658|Windhoek|Windhoek|Windhoek;"
        + "MG|-18.8792|47.5079|Antananarivo|Antananarivo|Antananarivo;"
        + "MU|-20.1609|57.5012|Porto Luís|Port Louis|Port Louis;"
        + "NZ|-41.2865|174.7762|Wellington|Wellington|Wellington";
    String[] capitalDoPais(String iso) {
        if (iso == null) return null;
        for (String item : CAPITAIS.split(";")) {
            String[] f = item.split("\\|");
            if (f.length == 6 && f[0].equalsIgnoreCase(iso.trim())) return f;
        }
        return null;
    }
    // Capital de estado brasileiro (buscar "Bahia" cai em Salvador).
    static final String CAPITAIS_ESTADO_BR =
        "acre|-9.9747|-67.8243|Rio Branco;alagoas|-9.6658|-35.7353|Maceió;"
        + "amapa|0.0349|-51.0694|Macapá;amazonas|-3.1190|-60.0217|Manaus;"
        + "bahia|-12.9714|-38.5124|Salvador;ceara|-3.7319|-38.5267|Fortaleza;"
        + "distrito federal|-15.7939|-47.8828|Brasília;"
        + "espirito santo|-20.3155|-40.3128|Vitória;goias|-16.6869|-49.2648|Goiânia;"
        + "maranhao|-2.5307|-44.3068|São Luís;mato grosso|-15.6014|-56.0979|Cuiabá;"
        + "mato grosso do sul|-20.4697|-54.6201|Campo Grande;"
        + "minas gerais|-19.9167|-43.9345|Belo Horizonte;"
        + "para|-1.4558|-48.5044|Belém;paraiba|-7.1195|-34.8450|João Pessoa;"
        + "parana|-25.4284|-49.2733|Curitiba;pernambuco|-8.0476|-34.8770|Recife;"
        + "piaui|-5.0892|-42.8016|Teresina;rio de janeiro|-22.9068|-43.1729|Rio de Janeiro;"
        + "rio grande do norte|-5.7945|-35.2110|Natal;"
        + "rio grande do sul|-30.0346|-51.2177|Porto Alegre;"
        + "rondonia|-8.7612|-63.9004|Porto Velho;roraima|2.8235|-60.6758|Boa Vista;"
        + "santa catarina|-27.5954|-48.5480|Florianópolis;"
        + "sao paulo|-23.5505|-46.6333|São Paulo;sergipe|-10.9472|-37.0731|Aracaju;"
        + "tocantins|-10.2491|-48.3243|Palmas";
    static String semAcento(String t) {
        return java.text.Normalizer.normalize(t == null ? "" : t,
                java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).trim();
    }
    String[] capitalDoEstadoBr(String nomeEstado) {
        String alvo = semAcento(nomeEstado);
        for (String item : CAPITAIS_ESTADO_BR.split(";")) {
            String[] f = item.split("\\|");
            if (f.length == 4 && f[0].equals(alvo)) return f;
        }
        return null;
    }
    static double lonPerto(double lon, double ref) {
        // Rota que cruza o Pacífico (Tóquio->EUA) não estica o mapa todo.
        return lon + 360.0 * Math.round((ref - lon) / 360.0);
    }

    // Nome em português que a base do mapa não conhece (Madri caía numa
    // aldeia na Índia, Helsinque numa rua em Salvador): busca pelo nome
    // que a base conhece. Só quando a busca inteira é esse nome.
    static String aliasLugar(String q) {
        switch (semAcento(q)) {
            case "ejito": case "egito": return "Egypt";
            case "polo norte": return "North Pole";
            case "polo sul": return "South Pole";
            case "madri": return "Madrid";
            case "helsinque": return "Helsinki";
            case "moscou": return "Moscow";
            case "milao": return "Milan";
            case "napoles": return "Naples";
            case "turim": return "Turin";
            case "florenca": return "Florence";
            case "veneza": return "Venice";
            case "sevilha": return "Seville";
            case "valencia": return "Valencia, Spain";
            case "edimburgo": return "Edinburgh";
            case "requiavique": return "Reykjavik";
            case "talim": return "Tallinn";
            case "zagrebe": return "Zagreb";
            case "liubliana": return "Ljubljana";
            case "tel avive": return "Tel Aviv";
            case "beirute": return "Beirut";
            case "bagda": return "Baghdad";
            case "teera": return "Tehran";
            case "cantao": return "Guangzhou";
            case "quioto": return "Kyoto";
            case "nova delhi": return "New Delhi";
            case "sao francisco": return "San Francisco";
            case "filadelfia": return "Philadelphia";
            case "nova orleans": return "New Orleans";
            case "sao domingos": return "Santo Domingo";
            case "cidade do cabo": return "Cape Town";
            case "cartum": return "Khartoum";
            case "adis abeba": return "Addis Ababa";
            case "nairobi": return "Nairobi";
            case "argel": return "Algiers";
            case "tunis": return "Tunis";
            case "tripolis": return "Tripoli";
            case "casablanca": return "Casablanca";
            case "marraquexe": return "Marrakesh";
            case "tanger": return "Tangier";
            case "monrovia": return "Monrovia";
            case "conacri": return "Conakry";
            case "bamaco": return "Bamako";
            case "uagadugu": return "Ouagadougou";
            case "genebra": return "Geneva";
            case "zurique": return "Zurich";
            case "bruxelas": return "Brussels";
            case "copenhague": return "Copenhagen";
            case "estocolmo": return "Stockholm";
            case "varsovia": return "Warsaw";
            case "praga": return "Prague";
            case "viena": return "Vienna";
            case "atenas": return "Athens";
            case "lisboa": return "Lisbon";
            case "berlim": return "Berlin";
            case "roma": return "Rome";
            case "paris": return "Paris, France";
            case "londres": return "London, United Kingdom";
            case "toquio": return "Tokyo";
            case "pequim": return "Beijing";
            case "xangai": return "Shanghai";
            case "seul": return "Seoul";
            case "bangcoc": return "Bangkok";
            case "hanoi": return "Hanoi";
            case "jacarta": return "Jakarta";
            case "singapura": return "Singapore";
            case "camberra": return "Canberra";
            case "nova york": case "nova iorque": return "New York";
            case "cidade do mexico": return "Mexico City";
            case "buenos aires": return "Buenos Aires";
            case "santiago": return "Santiago, Chile";
            case "belem": return "Belém, Pará, Brasil";
            case "cidade do panama": return "Panama City, Panama";
            case "vitoria": return "Vitória, Espírito Santo, Brasil";
            case "palmas": return "Palmas, Tocantins, Brasil";
            case "rio branco": return "Rio Branco, Acre, Brasil";
            default: return q;
        }
    }
    // Cidade grande antes de aldeia/rua com mesmo nome (Belém do Pará
    // antes de Belém da Cisjordânia; Santiago do Chile antes da aldeia
    // na Costa Rica). Busca de rua mantém a ordem da base.
    static boolean ehAeroporto(JSONObject o) {
        String classe = o.optString("class", ""), tipo = o.optString("type", "");
        String end = o.optString("addresstype", "");
        return "aeroway".equals(classe) || "aerodrome".equals(tipo)
                || "aerodrome".equals(end) || "airport".equals(tipo);
    }
    static boolean ehRua(JSONObject o) {
        if (o == null) return false;
        String classe = o.optString("class", "");
        String tipo = o.optString("type", "");
        String end = o.optString("addresstype", "");
        return "highway".equals(classe) || "road".equals(end)
                || "residential".equals(tipo) || "tertiary".equals(tipo)
                || "secondary".equals(tipo) || "primary".equals(tipo)
                || "unclassified".equals(tipo) || "living_street".equals(tipo)
                || "pedestrian".equals(tipo) || "footway".equals(tipo)
                || "path".equals(tipo) || "track".equals(tipo);
    }
    static boolean buscaDeAeroporto(String qMin) {
        return qMin.contains("aeroporto") || qMin.contains("aeroport")
                || qMin.contains("airport") || qMin.contains("aeropuerto")
                || qMin.contains("flughafen");
    }
    // Aeroportos conhecidos (nome|cidade|codigo|lat|lon): buscar
    // "aeroporto guarulhos"/"GRU"/"SBGR" cai no aeroporto certo, com
    // aviao, sem depender da ordem da base do mapa (video 2.19:
    // "Aeroporto" caiu num lugar sem nenhum aviao e "Aeroport" trouxe
    // bairro em Moscou antes de aeroporto de verdade).
    static final String AEROPORTOS_CONHECIDOS =
        "Aeroporto Internacional de Guarulhos|Guarulhos, São Paulo|GRU SBGR|-23.4356|-46.4731;"
        + "Aeroporto de Congonhas|São Paulo|CGH SBSP|-23.6261|-46.6564;"
        + "Aeroporto Internacional de Viracopos|Campinas|VCP SBKP|-23.0074|-47.1345;"
        + "Aeroporto Internacional do Galeão|Rio de Janeiro|GIG SBGL|-22.8099|-43.2505;"
        + "Aeroporto Santos Dumont|Rio de Janeiro|SDU SBRJ|-22.9105|-43.1631;"
        + "Aeroporto Internacional de Brasília|Brasília|BSB SBBR|-15.8692|-47.9208;"
        + "Aeroporto Internacional de Salvador|Salvador|SSA SBSV|-12.9086|-38.3225;"
        + "Aeroporto Internacional de Confins|Belo Horizonte|CNF SBCF|-19.6244|-43.9719;"
        + "Aeroporto da Pampulha|Belo Horizonte|PLU SBBH|-19.8512|-43.9506;"
        + "Aeroporto Internacional de Curitiba|Curitiba|CWB SBCT|-25.5285|-49.1758;"
        + "Aeroporto Internacional de Porto Alegre|Porto Alegre|POA SBPA|-29.9939|-51.1714;"
        + "Aeroporto Internacional de Recife|Recife|REC SBRF|-8.1264|-34.9236;"
        + "Aeroporto Internacional de Fortaleza|Fortaleza|FOR SBFZ|-3.7763|-38.5326;"
        + "Aeroporto Internacional de Manaus|Manaus|MAO SBEG|-3.0386|-60.0497;"
        + "Aeroporto Internacional de Belém|Belém|BEL SBBE|-1.3793|-48.4763;"
        + "Aeroporto Internacional de Florianópolis|Florianópolis|FLN SBFL|-27.6703|-48.5525;"
        + "Aeroporto Internacional de Vitória|Vitória|VIX SBVT|-20.2581|-40.2864;"
        + "Aeroporto Internacional de Goiânia|Goiânia|GYN SBGO|-16.6320|-49.2207;"
        + "Aeroporto Internacional de Cuiabá|Cuiabá|CGB SBCY|-15.6529|-56.0963;"
        + "Aeroporto Internacional de Natal|Natal|NAT SBSG|-5.7681|-35.3664;"
        + "Aeroporto Internacional de João Pessoa|João Pessoa|JPA SBJP|-7.1484|-34.9506;"
        + "Aeroporto Internacional de Maceió|Maceió|MCZ SBMO|-9.5108|-35.7917;"
        + "Aeroporto Internacional de Aracaju|Aracaju|AJU SBAR|-10.9840|-37.0703;"
        + "Aeroporto Internacional de São Luís|São Luís|SLZ SBSL|-2.5854|-44.2341;"
        + "Aeroporto Internacional de Teresina|Teresina|THE SBTE|-5.0609|-42.8235;"
        + "Aeroporto Internacional de Campo Grande|Campo Grande|CGR SBCG|-20.4687|-54.6725;"
        + "Aeroporto de Porto Seguro|Porto Seguro|BPS SBPS|-16.4386|-39.0808;"
        + "Aeroporto de Foz do Iguaçu|Foz do Iguaçu|IGU SBFI|-25.6003|-54.4850;"
        + "Aeroporto de Navegantes|Navegantes|NVT SBNF|-26.8798|-48.6514;"
        + "Aeroporto Internacional de Lisboa|Lisboa|LIS LPPT|38.7742|-9.1342;"
        + "Aeroporto do Porto|Porto|OPO LPPR|41.2481|-8.6814;"
        + "Aeroporto de Faro|Faro|FAO LPFR|37.0144|-7.9659;"
        + "Aeroporto de Madrid-Barajas|Madri|MAD LEMD|40.4983|-3.5676;"
        + "Aeroporto de Barcelona-El Prat|Barcelona|BCN LEBL|41.2974|2.0833;"
        + "Aeroporto de Londres Heathrow|Londres|LHR EGLL|51.4700|-0.4543;"
        + "Aeroporto de Amsterdã Schiphol|Amsterdã|AMS EHAM|52.3205|4.7683;"
        + "Aeroporto de Paris Charles de Gaulle|Paris|CDG LFPG|49.0097|2.5479;"
        + "Aeroporto de Frankfurt|Frankfurt|FRA EDDF|50.0379|8.5622;"
        + "Aeroporto de Nova York JFK|Nova York|JFK KJFK|40.6413|-73.7781;"
        + "Aeroporto de Miami|Miami|MIA KMIA|25.7959|-80.2870;"
        + "Aeroporto de Buenos Aires Ezeiza|Buenos Aires|EZE SAEZ|-34.8222|-58.5358;"
        + "Aeroporto de Santiago|Santiago|SCL SCEL|-33.3930|-70.7858;"
        + "Aeroporto de Tóquio Haneda|Tóquio|HND RJTT|35.5494|139.7798;"
        + "Aeroporto de Dubai|Dubai|DXB OMDB|25.2532|55.3657";
    // Sugestoes locais de aeroporto que combinam com a busca (nome,
    // cidade ou codigo). So entra se a pessoa falou aeroporto/codigo/
    // cidade do aeroporto; busca comum de cidade nao e sequestrada.
    java.util.List<String[]> aeroportosConhecidos(String consulta) {
        // Pontua e ordena: codigo exato > nome > cidade (palavra
        // inteira: "Porto" nao casa dentro de "aeroporto", era o
        // Congonhas caindo no Porto). Heathrow/Madrid por palavra.
        String q = semAcento(consulta);
        boolean querAeroporto = buscaDeAeroporto(q);
        boolean generico = q.equals("aeroporto") || q.equals("aeroport")
                || q.equals("airport") || q.equals("aeropuerto");
        // Generico sai como PALAVRA inteira: "porto" continua sendo
        // "porto" (antes casava dentro de "aeroPORTO" em todos).
        String resto = q.replaceAll("\\b(aeroporto|aeroport|airport|aeropuerto|flughafen|de|do|da|del|the)\\b", " ")
                .replaceAll("\\s+", " ").trim();
        java.util.Set<String> palavrasConsulta = new java.util.HashSet<>(
                java.util.Arrays.asList(q.split("[^a-z0-9]+")));
        java.util.List<String[]> achados = new java.util.ArrayList<>();
        java.util.Map<String[], Integer> pontos = new java.util.HashMap<>();
        for (String item : AEROPORTOS_CONHECIDOS.split(";")) {
            String[] f = item.split("\\|");
            if (f.length != 5) continue;
            int pts = 0;
            // Codigo como palavra em qualquer posicao: "aeroporto GRU",
            // "GRU aeroporto", "airport GRU" acham o aeroporto certo.
            for (String codigo : f[2].toLowerCase(Locale.ROOT).split(" "))
                if (palavrasConsulta.contains(codigo)) pts = 100;
            if (pts == 0 && generico) pts = 10;
            else if (pts == 0 && querAeroporto && !resto.isEmpty()) {
                // Nome sem o generico: "aeroporto do porto" -> "porto".
                String nome = semAcento(f[0])
                        .replaceFirst("^aeroporto (internacional )?(de |do |da )?", "")
                        .replaceFirst("^aeroporto ", "");
                String cidade = semAcento(f[1].split(",")[0]);
                if (nome.equals(resto) || cidade.equals(resto)) pts = 80;
                else if (nome.startsWith(resto + " ") || cidade.startsWith(resto + " ")) pts = 65;
                else if ((" " + nome + " ").contains(" " + resto + " ")
                        || (" " + cidade + " ").contains(" " + resto + " ")) pts = 60;
                else {
                    java.util.Set<String> palavrasNome = new java.util.HashSet<>(
                            java.util.Arrays.asList((nome + " " + cidade).split("[^a-z0-9]+")));
                    for (String palavra : resto.split(" "))
                        if (palavra.length() >= 4 && palavrasNome.contains(palavra))
                            pts = Math.max(pts, 50);
                }
            }
            if (pts > 0) { achados.add(f); pontos.put(f, pts); }
        }
        Collections.sort(achados, (x, y) -> Integer.compare(pontos.get(y), pontos.get(x)));
        return achados.size() > 4 ? achados.subList(0, 4) : achados;
    }
    void aplicarAeroportoConhecido(String[] f) {
        try {
            JSONObject o = new JSONObject();
            o.put("lat", f[3]); o.put("lon", f[4]);
            o.put("name", f[0]);
            o.put("display_name", f[0] + ", " + f[1]);
            o.put("addresstype", "aerodrome"); o.put("type", "aerodrome");
            o.put("class", "aeroway");
            aplicarLugar(o);
        } catch (Exception e) { /* sugestao local quebrada nao derruba */ }
    }
    static int prioridadeLugar(String tipo) {
        switch (tipo == null ? "" : tipo) {
            case "city": return 0;
            case "town": case "municipality": return 1;
            case "county": case "state": case "province": return 2;
            case "country": case "claimed_administrative": return 3;
            case "city_district": case "district": return 4;
            case "suburb": return 5;
            case "village": return 6;
            case "hamlet": return 7;
            default: return 8;
        }
    }

    static final ConcurrentHashMap<String, String[]> cachePaisesPorIso =
            new ConcurrentHashMap<>();
    static String[] paisesPorIso(String iso) {
        String[] nomes = cachePaisesPorIso.get(iso);
        if (nomes == null) {
            nomes = new String[]{
                new Locale("", iso).getDisplayCountry(Locale.forLanguageTag("pt-BR")),
                new Locale("", iso).getDisplayCountry(Locale.US),
                new Locale("", iso).getDisplayCountry(Locale.forLanguageTag("es-ES"))};
            cachePaisesPorIso.put(iso, nomes);
        }
        return nomes;
    }
    // País/capital conhecidos por prefixo: "bras"/"brasil"/"jap" não
    // dependem da ordem estranha do Nominatim pra sugestão certa.
    java.util.List<JSONObject> sugestoesLocaisLugar(String consulta) {
        java.util.List<JSONObject> out = new java.util.ArrayList<>();
        String q = semAcento(consulta);
        // Vídeo 24/12: "polo norte" caía numa rua de Ilhabela e
        // "ejito" numa capela em Uganda. Lugar especial/erro comum
        // ganha sugestão local certa, na frente do Nominatim.
        if (q.equals("polo norte") || q.equals("north pole") || q.equals("polo norte artico")
                || q.equals("polo sul") || q.equals("south pole")) {
            boolean norte = !q.contains("sul") && !q.contains("south");
            try {
                JSONObject o = new JSONObject();
                o.put("lat", norte ? "90" : "-90"); o.put("lon", "0");
                String nome = norte ? tr("Polo Norte","North Pole","Polo Norte")
                                    : tr("Polo Sul","South Pole","Polo Sur");
                o.put("name", nome);
                o.put("display_name", nome + tr(" (gelo, quase sem avião)"," (ice, almost no planes)"," (hielo, casi sin aviones)"));
                o.put("addresstype", "natural"); o.put("type", "natural");
                out.add(o);
            } catch (Exception ignored) {}
            return out;
        }
        if (q.equals("ejito")) q = "egito";
        // Multiword tambem tem sugestao local ("estados unidos",
        // "buenos aires"): sem internet nao morre a busca.
        if (q.length() < 3 || q.contains(",")) return out;
        java.util.List<Object[]> achados = new java.util.ArrayList<>();
        for (String item : CAPITAIS.split(";")) {
            String[] f = item.split("\\|");
            if (f.length != 6) continue;
            String[] paises = paisesPorIso(f[0]);
            int pts = 0; boolean capital = false;
            for (String nome : paises) {
                String n = semAcento(nome);
                if (n.equals(q)) pts = Math.max(pts, 100);
                else if (n.startsWith(q)) pts = Math.max(pts, 80);
                else if (q.startsWith(n + " ")) pts = Math.max(pts, 85);
            }
            for (int i = 3; i < 6; i++) {
                String n = semAcento(f[i]);
                if (n.equals(q)) { pts = Math.max(pts, 90); capital = true; }
                else if (n.startsWith(q)) { pts = Math.max(pts, 70); capital = true; }
                else if (q.startsWith(n + " ")) { pts = Math.max(pts, 75); capital = true; }
            }
            if (pts > 0) achados.add(new Object[]{pts, f, paises, capital});
        }
        Collections.sort(achados, (x, y) -> Integer.compare((Integer) y[0], (Integer) x[0]));
        for (Object[] a : achados.subList(0, Math.min(4, achados.size()))) {
            String[] f = (String[]) a[1];
            String[] paises = (String[]) a[2];
            boolean capital = (Boolean) a[3] && (Integer) a[0] < 80;
            try {
                JSONObject o = new JSONObject();
                o.put("lat", f[1]); o.put("lon", f[2]);
                if (capital) {
                    o.put("name", f[3 + idioma]);
                    o.put("display_name", f[3 + idioma] + ", " + paises[idioma]);
                    o.put("addresstype", "city"); o.put("type", "city");
                } else {
                    o.put("name", paises[idioma]);
                    o.put("display_name", paises[idioma] + " — " + tr("capital ", "capital ", "capital ") + f[3 + idioma]);
                    o.put("addresstype", "country"); o.put("type", "country");
                    JSONObject end = new JSONObject();
                    end.put("country", paises[idioma]);
                    end.put("country_code", f[0].toLowerCase(Locale.ROOT));
                    o.put("address", end);
                }
                out.add(o);
            } catch (Exception ignored) {}
        }
        return out;
    }

    // Autocompletar tipo mapa: digita 3+ letras, sugestões do Nominatim
    // aparecem embaixo do campo, toca na certa e o radar vai pra lá.
    void buscarSugestoes(String q, boolean aplicarSeUnica) {
        if (q == null || q.trim().length() < 3) {
            Toast.makeText(this, tr("Digite pelo menos 3 letras do lugar.","Type at least 3 letters of the place.","Escribe al menos 3 letras del lugar."), Toast.LENGTH_SHORT).show();
            return;
        }
        final String consulta = q.trim();
        final int geracao = ++geracaoSugestoes;
        mostrarBuscandoLugar();
        // Posicao propria NUNCA vai como viewbox pro Nominatim; so
        // lugar buscado, arredondado (vies de busca, nao precisao).
        final String viewbox = (temPosicao && centroEhLugar && centroValido(centroLat, centroLon))
                ? String.format(Locale.US, "&bounded=0&viewbox=%.1f,%.1f,%.1f,%.1f",
                        centroLon - 2, centroLat + 2, centroLon + 2, centroLat - 2)
                : "";
        boolean enfileirou = executarSeguro(sugestoesExec, () -> {
            if (geracao != geracaoSugestoes) return; // já digitou outra coisa, nem chama a API
            try {
                String lang = idioma == 1 ? "en" : idioma == 2 ? "es" : "pt-BR";
                String url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=10&dedupe=1&addressdetails=1&accept-language="
                        + lang + "&q=" + URLEncoder.encode(aliasLugar(consulta), "UTF-8")
                        + viewbox;
                JSONArray arr = new JSONArray(baixar(url, 10000));
                postSeguro(() -> {
                    if (geracao != geracaoSugestoes || sugestoesLugar == null) return;
                    limparSugestoes();
                    java.util.List<JSONObject> locais = sugestoesLocaisLugar(consulta);
                    if (arr.length() == 0 && locais.isEmpty()) {
                        sugestoesLugar.addView(linhaSugestao(tr(
                            "Não achei esse lugar. Confira o nome e tente de novo.",
                            "Place not found. Check the name and try again.",
                            "No encontré ese lugar. Revisa el nombre e inténtalo otra vez."), false));
                        rolarParaSugestoes();
                        return;
                    }
                    if (aplicarSeUnica && arr.length() == 1
                            && !ehRua(arr.optJSONObject(0))) {
                        aplicarLugar(arr.optJSONObject(0));
                        return;
                    }
                    java.util.List<JSONObject> ordenadas = new java.util.ArrayList<>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o != null) ordenadas.add(o);
                    }
                    String qMin = semAcento(consulta);
                    boolean buscaRua = qMin.startsWith("rua ") || qMin.startsWith("avenida ")
                            || qMin.startsWith("av ") || qMin.startsWith("estrada ")
                            || qMin.startsWith("rodovia ") || qMin.startsWith("alameda ")
                            || qMin.startsWith("travessa ") || qMin.startsWith("praca ");
                    boolean querAeroporto = buscaDeAeroporto(qMin);
                    if (!buscaRua) Collections.sort(ordenadas, (x, y) -> {
                        // Busca de aeroporto: aeroporto de verdade
                        // primeiro, bairro/rua/metro com nome parecido
                        // depois (era o "Aeroporto" sem aviao do video).
                        if (querAeroporto) {
                            boolean ax = ehAeroporto(x), ay = ehAeroporto(y);
                            if (ax != ay) return ax ? -1 : 1;
                        }
                        int px = ehAeroporto(x) ? 1
                                : prioridadeLugar(x.optString("addresstype", x.optString("type", "")));
                        int py = ehAeroporto(y) ? 1
                                : prioridadeLugar(y.optString("addresstype", y.optString("type", "")));
                        if (px != py) return Integer.compare(px, py);
                        return Double.compare(y.optDouble("importance", 0), x.optDouble("importance", 0));
                    });
                    java.util.Set<String> nomesVistos = new java.util.HashSet<>();
                    for (JSONObject o : locais) {
                        String nome = limparNomeLugar(o.optString("display_name", consulta));
                        if (!nomesVistos.add(nome.toLowerCase(Locale.ROOT))) continue;
                        TextView t = linhaSugestao("📍 " + nome, true);
                        final JSONObject alvoLocal = o;
                        t.setOnClickListener(cliqueSeguro(v -> aplicarLugar(alvoLocal)));
                        sugestoesLugar.addView(t);
                    }
                    for (String[] f : aeroportosConhecidos(consulta)) {
                        String rotulo = "✈️ " + f[0] + " (" + f[2].split(" ")[0] + "), " + f[1];
                        if (!nomesVistos.add(rotulo.toLowerCase(Locale.ROOT))) continue;
                        TextView t = linhaSugestao(rotulo, true);
                        final String[] alvoLocal = f;
                        t.setOnClickListener(cliqueSeguro(v -> aplicarAeroportoConhecido(alvoLocal)));
                        sugestoesLugar.addView(t);
                    }
                    for (int i = 0; i < ordenadas.size(); i++) {
                        JSONObject o = ordenadas.get(i);
                        if (o == null) continue;
                        // Busca de aeroporto nao sugere ponto de
                        // onibus/rua/bairro (2.32): so aerodromo.
                        if (querAeroporto && !ehAeroporto(o)) continue;
                        // Rua/bairro nao vira centro buscado (2.32):
                        // "jama" caia em Calle Cooperativa Jamaica.
                        if (!buscaRua && ehRua(o)) continue;
                        String nome = limparNomeLugar(o.optString("display_name", consulta));
                        if (!nomesVistos.add(nome.toLowerCase(Locale.ROOT))) continue;
                        TextView t = linhaSugestao((ehAeroporto(o) ? "✈️ " : "📍 ") + nome, true);
                        final JSONObject alvo = o;
                        t.setOnClickListener(cliqueSeguro(v -> aplicarLugar(alvo)));
                        sugestoesLugar.addView(t);
                    }
                    rolarParaSugestoes();
                });
            } catch (Throwable e) {
                postSeguro(() -> {
                    if (geracao != geracaoSugestoes || sugestoesLugar == null) return;
                    limparSugestoes();
                    TextView t = linhaSugestao(tr(
                        "⚠️ Não consegui buscar agora. Toque aqui pra tentar de novo.",
                        "⚠️ Search failed. Tap here to try again.",
                        "⚠️ No pude buscar ahora. Toca aquí para reintentar."), true);
                    t.setOnClickListener(cliqueSeguro(v -> buscarSugestoes(consulta, aplicarSeUnica)));
                    sugestoesLugar.addView(t);
                    rolarParaSugestoes();
                });
            }
        });
        if (!enfileirou) {
            // Fila cheia/fechada: nao fica "buscando" pra sempre.
            limparSugestoes();
            TextView t = linhaSugestao(tr(
                "⚠️ Não consegui buscar agora. Toque aqui pra tentar de novo.",
                "⚠️ Search failed. Tap here to try again.",
                "⚠️ No pude buscar ahora. Toca aquí para reintentar."), true);
            t.setOnClickListener(cliqueSeguro(v -> buscarSugestoes(consulta, aplicarSeUnica)));
            if (sugestoesLugar != null) sugestoesLugar.addView(t);
        }
    }
    void buscarLugar() {
        String q = campoLugar == null ? "" : campoLugar.getText().toString().trim();
        handler.removeCallbacks(buscaSugestoesAgrupada);
        buscarSugestoes(q, true);
    }
    void aplicarLugar(JSONObject o) {
        if (o == null) return;
        double la = o.optDouble("lat", Double.NaN), lo = o.optDouble("lon", Double.NaN);
        if (!centroValido(la, lo)) return;
        String nome = limparNomeLugar(o.optString("display_name", ""));
        String curto = o.optString("name", "").trim();
        if (curto.isEmpty()) curto = nome.split(",")[0].trim();
        if (curto.isEmpty()) curto = tr("lugar buscado","searched place","lugar buscado");
        String tipo = o.optString("addresstype", o.optString("type", ""));
        notaCentroPais = ""; notaCentroCapital = ""; notaCentroGrande = false;
        notaPaisNomes = null; notaCapitalNomes = null;
        JSONObject endPais = o.optJSONObject("address");
        boolean ehPais = "country".equals(tipo)
                || ("claimed_administrative".equals(tipo) && endPais != null
                    && semAcento(curto).equals(semAcento(endPais.optString("country", ""))));
        if (ehPais) {
            JSONObject end = endPais;
            String iso = end == null ? "" : end.optString("country_code", "");
            String[] cap = capitalDoPais(iso);
            if (cap != null) {
                la = Double.parseDouble(cap[1]); lo = Double.parseDouble(cap[2]);
                // Pais e capital nos 3 idiomas: trocar lingua nao mistura
                // (era "Radar em Tokyo, capital de Japan" em portugues).
                notaCapitalNomes = new String[]{cap[3], cap[4], cap[5]};
                notaPaisNomes = new String[]{
                    new Locale("", iso).getDisplayCountry(Locale.forLanguageTag("pt-BR")),
                    new Locale("", iso).getDisplayCountry(Locale.US),
                    new Locale("", iso).getDisplayCountry(Locale.forLanguageTag("es-ES"))};
                if (!nomeLegivel(notaPaisNomes[0])) notaPaisNomes = new String[]{curto, curto, curto};
                notaCentroPais = nomePaisAtual();
                notaCentroCapital = nomeCapitalAtual();
                curto = notaCentroCapital;
            } else notaCentroGrande = true;
        } else if ("state".equals(tipo) || "region".equals(tipo)) {
            String[] cap = capitalDoEstadoBr(curto);
            String regiao = semAcento(curto);
            if (cap == null && (regiao.equals("holanda") || regiao.equals("paises baixos")))
                cap = new String[]{"", "52.3676", "4.9041", "Amsterdã", "Amsterdam", "Ámsterdam"};
            if (cap == null && regiao.equals("inglaterra"))
                cap = new String[]{"", "51.5074", "-0.1278", "Londres", "London", "Londres"};
            if (cap == null && regiao.equals("escocia"))
                cap = new String[]{"", "55.9533", "-3.1883", "Edimburgo", "Edinburgh", "Edimburgo"};
            if (cap == null && regiao.equals("catalunha"))
                cap = new String[]{"", "41.3874", "2.1686", "Barcelona", "Barcelona", "Barcelona"};
            if (cap != null) {
                la = Double.parseDouble(cap[1]); lo = Double.parseDouble(cap[2]);
                notaPaisNomes = new String[]{curto, curto, curto};
                notaCapitalNomes = cap.length >= 6
                        ? new String[]{cap[3], cap[4], cap[5]}
                        : new String[]{cap[3], cap[3], cap[3]};
                notaCentroPais = nomePaisAtual();
                notaCentroCapital = nomeCapitalAtual();
                curto = notaCentroCapital;
            } else {
                // Município grande chamado "state" pela base (Xangai,
                // Cidade do México) não é lugar gigante: só avisa se a
                // caixa do lugar for realmente grande.
                JSONArray caixa = o.optJSONArray("boundingbox");
                double spanLat = 99, spanLon = 99;
                if (caixa != null && caixa.length() == 4) {
                    spanLat = Math.abs(caixa.optDouble(1) - caixa.optDouble(0));
                    spanLon = Math.abs(caixa.optDouble(3) - caixa.optDouble(2));
                }
                notaCentroGrande = spanLat > 3 || spanLon > 3;
            }
        }
        geracaoPosicao++; pararOuvintePosicao(); aguardandoPosicao = false;
        temPosicao = true; exemplo = false;
        centroLat = la; centroLon = lo; centroNome = curto; centroEhLugar = true;
        salvarLugarAtual();
        geracaoBusca++;
        avioes.clear(); selecionado = null; limiteCartoes = CARTOES_POR_JANELA;
        ultimaBuscaBoaEm = 0; ultimoErro = ""; falhasSeguidas = 0;
        fonteUltimaBoa = "—"; fonteUltimaBoaIdx = -1; raioUltimaBoa = -1;
        proximaTentativaEm = 0;
        limparCampoBusca();
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && campoLugar != null)
                imm.hideSoftInputFromWindow(campoLugar.getWindowToken(), 0);
        } catch (Exception ignored) {}
        painelAberto = false;
        if (painelMais != null) painelMais.setVisibility(View.GONE);
        aplicarIdioma();
        desenharLista(); mostrarDetalhe();
        if (mapa != null) mapa.invalidate();
        atualizarStatus();
        if (!nomeCapitalAtual().isEmpty())
            mostrarAvisoInteiro(tr(nomePaisAtual() + " é grande: radar em " + nomeCapitalAtual() + ", a capital. Busque uma cidade se quiser outro lugar.",
                nomePaisAtual() + " is large: radar on " + nomeCapitalAtual() + ", the capital. Search a city for another place.",
                nomePaisAtual() + " es grande: radar en " + nomeCapitalAtual() + ", la capital. Busca una ciudad para otro lugar."));
        else if (notaCentroGrande)
            mostrarAvisoInteiro(tr("Isso é um lugar bem grande: o radar cai no meio dele e pode parecer vazio. Se ficar vazio, busque uma cidade.",
                "That is a very large place: the radar centers in the middle and may look empty. If empty, search a city.",
                "Es un lugar muy grande: el radar cae en el medio y puede verse vacío. Si queda vacío, busca una ciudad."));
        buscarInterno(BUSCA_FORCAR);
    }
    // Centro buscado mantem o nome que a pessoa escolheu. Nada de reverse
    // geocode: ele trocava Toquio pelo bairro (Suginami) ao mudar a lingua,
    // cidade que ninguem escolheu. So capital conhecida traduz pela tabela;
    // outro nome proprio escolhido fica como foi escolhido.
    void atualizarNomeCentroIdioma() {
        if (notaCapitalNomes != null) {
            centroNome = nomeCapitalAtual();
        } else {
            String[] f = capitaisPorNome().get(semAcento(centroNome));
            if (f != null) centroNome = f[3 + idioma];
        }
        atualizarStatus();
        if (mapa != null) mapa.invalidate();
    }

    int compararVersao(String a, String b) {
        String[] pa = a.replaceAll("[^0-9.]", "").split("\\.");
        String[] pb = b.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            long va = 0, vb = 0;
            try { if (i < pa.length && !pa[i].isEmpty()) va = Long.parseLong(pa[i]); }
            catch (Exception ignored) { va = 999999; }
            try { if (i < pb.length && !pb[i].isEmpty()) vb = Long.parseLong(pb[i]); }
            catch (Exception ignored) { vb = 999999; }
            if (va != vb) return Long.compare(va, vb);
        }
        return 0;
    }
    void verificarVersaoNova() {
        executarSeguro(prioridadeExec, () -> {
            try {
                // Mesmo baixarResposta: prazo total + teto de tamanho
                // (antes lia corpo gigante inteiro sem limite).
                RespostaHttp resp = baixarResposta(
                    "https://api.github.com/repos/kevin-linux-br/kevin-aviao/releases/latest",
                    8000, 512_000);
                if (resp.codigo != 200) return;
                JSONObject j = new JSONObject(resp.corpo);
                String tagBruta = j.optString("tag_name", "");
                // Pre-lancamento (2.28-beta) nao e versao nova estavel.
                if (tagBruta.contains("-") || j.optBoolean("prerelease", false)) return;
                String tag = tagBruta.replaceFirst("^[vV]", "");
                if (tag.isEmpty() || compararVersao(tag, VERSAO) <= 0) return;
                String apk = "", apkQualquer = "";
                JSONArray assets = j.optJSONArray("assets");
                if (assets != null) for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String nomeAsset = a.optString("name", "").toLowerCase(Locale.ROOT);
                    if (!nomeAsset.endsWith(".apk")) continue;
                    String urlAsset = a.optString("browser_download_url", "");
                    if (apkQualquer.isEmpty()) apkQualquer = urlAsset;
                    if (nomeAsset.contains(tag)) apk = urlAsset;
                }
                if (apk.isEmpty()) apk = apkQualquer;
                final String destino = !apk.isEmpty() ? apk : j.optString("html_url", "");
                // So abre https do GitHub, nada de URL estranha.
                if (!destino.startsWith("https://github.com/")
                        && !destino.startsWith("https://objects.githubusercontent.com/"))
                    return;
                postSeguro(() -> {
                    urlVersaoNova = destino;
                    tagVersaoNova = tag;
                    if (btnVersaoNova != null) {
                        aplicarIdioma();
                        btnVersaoNova.setVisibility(View.VISIBLE);
                    }
                });
            } catch (Throwable ignored) { /* sem internet/sem release: silêncio, sem inventar */ }
        });
    }
    void abrirVersaoNova() {
        if (urlVersaoNova.isEmpty()
                || (!urlVersaoNova.startsWith("https://github.com/")
                    && !urlVersaoNova.startsWith("https://objects.githubusercontent.com/")))
            return;
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(urlVersaoNova))); }
        catch (Exception e) { Toast.makeText(this, tr("Não consegui abrir o download.","Could not open download.","No pude abrir la descarga."), Toast.LENGTH_LONG).show(); }
    }

    // Silhueta por tipo (2.29), desenhada por nós, vista de cima.
    // Mapeamento conservador: só afirma o que o tipo/categoria dizem.
    static final int SIL_GENERICO = 0, SIL_JATO = 1, SIL_JATO_GRANDE2 = 2,
            SIL_JATO_GRANDE4 = 3, SIL_TURBOELICE = 4, SIL_HELICOPTERO = 5,
            SIL_PEQUENO = 6, SIL_CARGUEIRO = 7, SIL_JATO3_TRAS = 8,
            SIL_JATO_TRAS = 9, SIL_TURBO4 = 10, SIL_TURBO1 = 11;
    int categoriaSilhueta(Aviao a) {
        String t = a.tipo == null ? "" : a.tipo.toUpperCase(Locale.ROOT).trim();
        String idt = (a.idTipo == null ? "" : a.idTipo).toLowerCase(Locale.ROOT);
        String dono = (a.idDono == null ? "" : a.idDono).toLowerCase(Locale.ROOT);
        String comp = companhia(a.voo);
        // Helicóptero: categoria A7, tipos conhecidos OU identidade
        // textual (2.32: "A.109 S Grand", "Bell 429", "Robinson R66"
        // chegavam so como texto e viravam jato generico).
        String idtLimpo = idt.replace(".", "").replace("-", "").replace(" ", "");
        if ("A7".equals(a.categoria) || idt.contains("helicopter")
                || idt.contains("helicóptero")
                || idtLimpo.matches(".*(a109|aw109|aw119|aw139|aw169|aw189|bell206|bell407|bell412|bell429|bell430|robinsonr22|robinsonr44|robinsonr66|sikorskys76|sikorskys92|airbush1[0-9]{2}|eurocopter|agusta).*")
                || t.matches("H12[0-9]|H13[0-9]|H14[0-9]|H15[0-9]|H16[0-9]|EC[0-9]{2}|AS[0-9]{2}|B06|B07|B212|B407|B412|B429|B430|R22|R44|R66|S61|S70|S76|S92|AW[0-9]{2}|A109|A119|A139|A169|A189|UH1|H60|H47|MI8|MI17|KA32|MD50|MD60|EH10|NH90"))
            return SIL_HELICOPTERO;
        // Cargueiro só confirmado: companhia de carga conhecida,
        // dono de carga ou tipo militar de carga conhecido.
        boolean cargaConfirmada = comp.contains("(carga)")
                || dono.contains("cargo") || dono.contains("freight")
                || dono.contains("fedex") || dono.contains("ups")
                || t.equals("C390") || t.equals("KC39") || t.equals("C17")
                || t.equals("C130") || t.equals("C30J") || t.equals("A400")
                || t.equals("AN12") || t.equals("AN22") || t.equals("AN124")
                || t.equals("IL76") || t.equals("IL96");
        if (cargaConfirmada) return SIL_CARGUEIRO;
        // Cruzamento com a lista mundial ICAO (2.32): formato real
        // do codigo, sem chutar. B722/MD11/DC10 = 3 atras.
        char formato = formatoDoTipo(t);
        switch (formato) {
            case 'H': return SIL_HELICOPTERO;
            case 'S': return SIL_TURBO1;
            case 'T': return SIL_TURBOELICE;
            case 'U': return SIL_TURBO4;
            case 'P': return SIL_PEQUENO;
            case '3': return SIL_JATO3_TRAS;
            case 'R': return SIL_JATO_TRAS;
            case 'W': return SIL_JATO_GRANDE2;
            case '4': return SIL_JATO_GRANDE4;
            case 'J': case '1': return SIL_JATO;
            case 'G': return SIL_GENERICO;
            default: break;
        }
        if (t.equals("C390") || t.equals("KC39")) return SIL_TURBO4;
        // 4 motores só quando o tipo realmente tem 4
        if (t.matches("B74[0-9]|B748|A38[0-9]|A340|A342|A343|A345|A346|B707|L101|IL86|IL96|AN124|C5|C5M")
                || idtLimpo.matches(".*(boeing747|airbusa380|airbusa340).*"))
            return SIL_JATO_GRANDE4;
        // Jato grande de 2 motores (777, 787, A330, A350...)
        if (t.matches("B77[0-9W]|B78[0-9X]|B76[0-9]|A33[0-9]|A35[0-9K]|A30[0-9]")
                || idtLimpo.matches(".*(boeing777|boeing787|boeing767|airbusa330|airbusa350).*")
                || "A5".equals(a.categoria))
            return SIL_JATO_GRANDE2;
        // Turboélice: asa reta + hélices
        if (t.matches("AT4[0-9]|AT7[0-9]|DH8[A-D]|DHC6|DHC7|SF34|SB20|E120|E110|C208|BE20|B350|PC12|PC6|TBM[0-9]|P180|JS[0-9]{2}|F50|F60|L410|AN24|AN26|AN32|C212|CN35|SW[0-9]")
                || idt.contains("turboprop") || idt.contains("turboélice")
                || idtLimpo.matches(".*(atr42|atr72|dash8|q400|caravan|kingair|pilatuspc12).*"))
            return SIL_TURBOELICE;
        // Avião pequeno a pistão / escola
        if ("A1".equals(a.categoria)
                || t.matches("C1[0-9]{2}|C20[0-9]|PA[0-9]{2}|P28[0-9]|DA[0-9]{2}|SR2[0-9]|BE[0-9]{2}|M20[0-9]|AA5|DR40|P208|TL20|RV[0-9]{1,2}")
                || idt.contains("piston")
                || idtLimpo.matches(".*(cirrussr2[0-9]|cessna1[0-9]{2}|cessna182|piper|diamond da|beechcraftbonanza).*"))
            return SIL_PEQUENO;
        // Jato comum conhecido (737, A320, E-Jets, jatinho...)
        if (t.matches("B73[0-9M]|B37M|B38M|B39M|B72[0-9]|B75[0-9]|A31[89]|A32[0-9N]|A20N|A21N|A22[0-9]|E1[0-9]{2}|E29[0-9]|CRJ[0-9X]|BCS[0-9]|E50P|E55P|E35L|E45X|GL5T|GLEX|GLF[0-9]|C25[0-9A-Z]|C56X|C68A|CL[0-9]{2}|H25[0-9]|LJ[0-9]{2}|F2TH|FA[0-9]X|PC24|E314|TUCA|MD8[0-9]|MD9[0-9]|B71[0-9]")
                || idtLimpo.matches(".*(boeing737|airbusa31[89]|airbusa32[0-9]|embraere1[0-9]{2}|phenom100|phenom300|legacy|global|gulfstream|learjet|falcon|challenger|citation).*")
                || "A2".equals(a.categoria) || "A3".equals(a.categoria)
                || "A4".equals(a.categoria) || "A6".equals(a.categoria))
            return SIL_JATO;
        if (!t.isEmpty() || !idt.isEmpty()) {
            // Tipo presente mas fora da tabela: genérico honesto,
            // sem chutar formato. (Categoria B = balão/planador etc.)
            return SIL_GENERICO;
        }
        return SIL_GENERICO;
    }
    String rotuloSilhueta(int sil) {
        switch (sil) {
            case SIL_JATO: return tr("jato","jet","jet");
            case SIL_JATO_GRANDE2: case SIL_JATO_GRANDE4:
                return tr("jato grande","large jet","jet grande");
            case SIL_TURBOELICE: return tr("turboélice","turboprop","turbohélice");
            case SIL_HELICOPTERO: return tr("helicóptero","helicopter","helicóptero");
            case SIL_PEQUENO: return tr("avião pequeno","small plane","avión pequeño");
            case SIL_CARGUEIRO: return tr("cargueiro","cargo plane","carguero");
            case SIL_JATO3_TRAS: return tr("jato de 3 motores","3-engine jet","jet de 3 motores");
            case SIL_JATO_TRAS: return tr("jato","jet","jet");
            case SIL_TURBO4: return tr("turboélice de 4 motores","4-engine turboprop","turbohélice de 4 motores");
            case SIL_TURBO1: return tr("turboélice monomotor","single-engine turboprop","turbohélice monomotor");
            default: return tr("tipo não informado","type not reported","tipo no informado");
        }
    }
    class SilhuetaView extends View {
        int tipo = SIL_GENERICO;
        char formato = 0;
        int cor = 0xFF78C8FF; // cor do proprio aviao (2.32)
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path caminho = new Path();
        SilhuetaView() { super(MainActivity.this); }
        @Override protected void onDraw(Canvas c) {
            try { desenhar(c); } catch (Throwable t) { /* desenho bonus */ }
        }
        void poli(Canvas c, float cx, float cy, float u, float[][] pts) {
            caminho.rewind();
            caminho.moveTo(cx + pts[0][0] * u, cy + pts[0][1] * u);
            for (int i = 1; i < pts.length; i++)
                caminho.lineTo(cx + pts[i][0] * u, cy + pts[i][1] * u);
            caminho.close();
            c.drawPath(caminho, p);
        }
        void desenhar(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float u = Math.min(getWidth(), getHeight()) / 100f;
            int azul = cor, claro = 0xFFEBF5FF;
            p.setStyle(Paint.Style.FILL); p.setColor(azul);
            if (tipo == SIL_HELICOPTERO) {
                // 2.32: tudo dentro da caixa (antes a cauda passava
                // de +72 e cortava, sobrando um oval estreito).
                // Corpo largo, rotor em X por cima, cauda fina com
                // rotorzinho: reconhece como helicoptero de cima.
                p.setStrokeWidth(5*u); p.setStyle(Paint.Style.STROKE);
                c.drawLine(cx - 44*u, cy - 34*u, cx + 44*u, cy + 6*u, p);
                c.drawLine(cx + 44*u, cy - 34*u, cx - 44*u, cy + 6*u, p);
                p.setStyle(Paint.Style.FILL);
                c.drawOval(cx - 19*u, cy - 34*u, cx + 19*u, cy + 22*u, p);
                poli(c, cx, cy, u, new float[][]{{-6,14},{6,14},{3,44},{-3,44}});
                p.setColor(claro);
                c.drawOval(cx - 11*u, cy - 30*u, cx + 11*u, cy - 8*u, p);
                p.setColor(azul); p.setStrokeWidth(4*u);
                p.setStyle(Paint.Style.STROKE);
                c.drawLine(cx - 13*u, cy + 44*u, cx + 13*u, cy + 44*u, p);
                c.drawLine(cx, cy + 34*u, cx, cy + 54*u, p);
                c.drawCircle(cx, cy - 14*u, 5*u, p);
                return;
            }
            boolean turbo = tipo == SIL_TURBOELICE || tipo == SIL_TURBO4 || tipo == SIL_TURBO1;
            boolean pequeno = tipo == SIL_PEQUENO;
            boolean generico = tipo == SIL_GENERICO;
            float largCorpo = tipo == SIL_CARGUEIRO ? 17 : 12;
            // corpo
            poli(c, cx, cy, u, new float[][]{{0,-46},{largCorpo,-16},{largCorpo,34},
                    {6,46},{-6,46},{-largCorpo,34},{-largCorpo,-16}});
            if (generico) {
                // Generico neutro (2.32): sem cara de jato, sem motor
                // afirmado: corpo + asa reta simples.
                c.drawRect(cx - 42*u, cy - 6*u, cx + 42*u, cy + 4*u, p);
            } else if (turbo || pequeno) {
                // asa reta (turboélice/pequeno), não inclinada
                float wy = pequeno ? -14 : -4;
                float span = pequeno ? 44 : 48;
                c.drawRect(cx - span*u, cy + wy*u, cx + span*u, cy + (wy + 10)*u, p);
            } else {
                // asa inclinada pra trás (jato/cargueiro/genérico)
                poli(c, cx, cy, u, new float[][]{{-8,-10},{-50,20},{-50,30},{-8,14}});
                poli(c, cx, cy, u, new float[][]{{8,-10},{50,20},{50,30},{8,14}});
            }
            // cauda
            poli(c, cx, cy, u, new float[][]{{-5,38},{-24,54},{-24,60},{-4,48}});
            poli(c, cx, cy, u, new float[][]{{5,38},{24,54},{24,60},{4,48}});
            p.setColor(claro);
            if (turbo) {
                if (tipo == SIL_TURBO1) {
                    // Monomotor (Caravan C208): helice no nariz, nada nas asas.
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(4*u);
                    c.drawLine(cx - 24*u, cy - 46*u, cx + 24*u, cy - 46*u, p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(cx, cy - 46*u, 5*u, p);
                }
                for (float ex : (tipo == SIL_TURBO4
                        ? new float[]{-40, -20, 20, 40}
                        : tipo == SIL_TURBO1 ? new float[]{} : new float[]{-30, 30})) {
                    c.drawOval(cx + (ex-5)*u, cy - 4*u, cx + (ex+5)*u, cy + 16*u, p);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3*u);
                    c.drawLine(cx + (ex-16)*u, cy + 2*u, cx + (ex+16)*u, cy + 2*u, p);
                    p.setStyle(Paint.Style.FILL);
                }
            } else if (pequeno) {
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3*u);
                c.drawLine(cx - 18*u, cy - 44*u, cx + 18*u, cy - 44*u, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy - 44*u, 4*u, p);
            } else if (!generico) {
                if (tipo == SIL_JATO3_TRAS) {
                    // 3 motores atras (727/MD11/DC10): dois nas laterais
                    // da cauda + um no meio.
                    for (float ex : new float[]{-17, 17})
                        c.drawOval(cx + (ex-5)*u, cy + 26*u, cx + (ex+5)*u, cy + 46*u, p);
                    c.drawOval(cx - 5*u, cy + 34*u, cx + 5*u, cy + 54*u, p);
                } else if (tipo == SIL_JATO_TRAS) {
                    for (float ex : new float[]{-17, 17})
                        c.drawOval(cx + (ex-5)*u, cy + 26*u, cx + (ex+5)*u, cy + 46*u, p);
                } else {
                    float[] motores = tipo == SIL_JATO_GRANDE4
                            || (tipo == SIL_CARGUEIRO && (formato == '4' || formato == 'U'))
                            ? new float[]{-38, -19, 19, 38} : new float[]{-29, 29};
                    if (tipo == SIL_CARGUEIRO && formato != '4' && formato != 'U')
                        motores = new float[]{-29, 29};
                    for (float ex : motores)
                        c.drawOval(cx + (ex-5)*u, cy + 10*u, cx + (ex+5)*u, cy + 28*u, p);
                }
            }
        }
    }

    class MapaView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Cores/densidade uma vez só: parseColor e getResources por
        // avião, a 10 quadros/s, era trabalho à toa na thread da tela.
        static final int COR_ANEL = 0xFF2563EB, COR_ANEL_FRACO = 0xFF1E3A5F,
                COR_LETRA = 0xFF93C5FD, COR_CINZA = 0xFF64748B,
                COR_CENTRO = 0xFFFACC15,
                COR_MIL = 0xFFFB923C, COR_CIVIL = 0xFF38BDF8,
                COR_SOLO = 0xFF94A3B8,
                COR_NOME = 0xFFBFDBFE, COR_NOME_SEL = 0xFFFFFFFF,
                COR_LINHA = 0xFF475569, COR_VAZIO = 0xFF94A3B8,
                COR_FUNDO_NOME = 0xB3081426, COR_FUNDO_CENTRO = 0xCC081426;
        float densidade = 0;
        int dpMapa(int v) {
            if (densidade == 0) densidade = getResources().getDisplayMetrics().density;
            return (int) (v * densidade + 0.5f);
        }
        boolean quadroAgendado = false;
        void agendarQuadro() {
            if (quadroAgendado) return; // um redesenho por vez, sem acumular
            quadroAgendado = true;
            postInvalidateDelayed(100); // 10 quadros/s: movimento contínuo sem travar a tela
        }
        @Override protected void onDetachedFromWindow() {
            quadroAgendado = false; // post descartado nao trava a animacao
            super.onDetachedFromWindow();
        }
        MapaView() { super(MainActivity.this); setBackgroundColor(0xFF0A1E3D); }

        // Buffers reusaveis do quadro (2.28): nada de float[]/Rect/Path/
        // lista nova por aviao a 10 quadros/s.
        final Path triPath = new Path();
        final double[] agoraTmp = new double[2];
        Aviao[] bufAvioes = new Aviao[64];
        float[] bufX = new float[64], bufY = new float[64];
        String[] bufChave = new String[64], bufNome = new String[64];
        boolean[] bufTemNome = new boolean[64], bufAtiva = new boolean[64];
        int[] bufDesvioAntes = new int[64];
        float[] bufLarguraNome = new float[64];
        Integer[] bufOrdem = new Integer[64];
        float[] bufOcupados = new float[64 * 4];
        float[] bufTriangulos = new float[64 * 4];
        void garantirBuffers(int n) {
            if (bufAvioes.length >= n) return;
            int tam = Math.max(n, bufAvioes.length * 2);
            bufAvioes = new Aviao[tam];
            bufX = new float[tam]; bufY = new float[tam];
            bufChave = new String[tam]; bufNome = new String[tam];
            bufTemNome = new boolean[tam]; bufAtiva = new boolean[tam];
            bufDesvioAntes = new int[tam];
            bufLarguraNome = new float[tam];
            bufOrdem = new Integer[tam];
            bufOcupados = new float[(tam + 8) * 4];
            bufTriangulos = new float[tam * 4];
        }
        // Cache do layout de etiquetas: recalcular colisao a cada
        // 100 ms era o custo quadratico. Layout vale 450 ms (nome
        // acompanha o triangulo pelo desvio guardado); selecao/raio/
        // giro/conjunto mudando recalcula na hora.
        long etiquetasCalculadasEm = 0;
        int assinaturaEtiquetas = 0;
        double giroEtiquetas = 0;

        float[] xy(Aviao a, float cx, float cy, float escala) {
            float[] out = new float[2];
            xyEm(a, cx, cy, escala, out);
            return out;
        }
        void xyEm(Aviao a, float cx, float cy, float escala, float[] out) {
            double[] agora = a.latLonAgoraEm(agoraTmp);
            // Projecao por distancia+rumo reais do centro: cruza a
            // linha de data (lon 179,9 x -179,9) e nao achata no polo,
            // onde cos(lat)~0 jogava todo mundo numa linha vertical.
            double distKm = distanciaKm(centroLat, centroLon, agora[0], agora[1]);
            double rumo = rumoGraus(centroLat, centroLon, agora[0], agora[1]);
            double radRumo = Math.toRadians(rumo);
            double dx = distKm * Math.sin(radRumo) * escala;
            double dy = -distKm * Math.cos(radRumo) * escala;
            double giro = giroMapaGraus();
            if (giro != 0) {
                // Girar comigo: quem está na direção pra onde a pessoa está
                // virada cai na parte de cima do mapa. O toque usa esta
                // mesma conta, então selecionar continua certo girado.
                double rad = Math.toRadians(-giro);
                double cos = Math.cos(rad), sen = Math.sin(rad);
                double giradoX = dx * cos - dy * sen;
                double giradoY = dx * sen + dy * cos;
                dx = giradoX; dy = giradoY;
            }
            out[0] = cx + (float) dx;
            out[1] = cy + (float) dy;
        }
        // Ponto do mapa numa direção real (0=Norte, 90=Leste...), já girado.
        float[] pontoDirecao(double direcaoGraus, float distanciaPx, float cx, float cy) {
            double rad = Math.toRadians(direcaoGraus - giroMapaGraus());
            return new float[]{
                    cx + (float) (Math.sin(rad) * distanciaPx),
                    cy - (float) (Math.cos(rad) * distanciaPx)};
        }

        @Override protected void onDraw(Canvas c) {
            try {
                desenharRadar(c);
            } catch (Throwable t) {
                // desenho que falha uma vez não vira falha contínua;
                // o próximo quadro tenta de novo
                quadroAgendado = false;
            }
        }

        void desenharRadar(Canvas c) {
            super.onDraw(c);
            quadroAgendado = false;
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float raioPx = Math.min(cx, cy) - dpMapa(18);
            float escala = raioPx / Math.max(1, raioKm);

            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.5f);
            for (int i = 1; i <= 3; i++) {
                p.setColor(i == 3 ? COR_ANEL : COR_ANEL_FRACO);
                c.drawCircle(cx, cy, raioPx * i / 3f, p);
            }
            p.setColor(COR_ANEL_FRACO);
            float[] norteLinha = pontoDirecao(0, raioPx, cx, cy);
            float[] sulLinha = pontoDirecao(180, raioPx, cx, cy);
            float[] lesteLinha = pontoDirecao(90, raioPx, cx, cy);
            float[] oesteLinha = pontoDirecao(270, raioPx, cx, cy);
            c.drawLine(norteLinha[0], norteLinha[1], sulLinha[0], sulLinha[1], p);
            c.drawLine(lesteLinha[0], lesteLinha[1], oesteLinha[0], oesteLinha[1], p);

            p.setStyle(Paint.Style.FILL);
            p.setColor(COR_LETRA);
            p.setTextAlign(Paint.Align.CENTER);
            // 8 posicoes da bussola (2.30): siglas na borda do radar,
            // girando junto com Girar comigo (pontoDirecao ja gira),
            // texto sempre em pe, fora do circulo pra nao cobrir aviao.
            for (int i = 0; i < 8; i++) {
                String sigla = siglaCardeal(i * 45.0);
                p.setTextSize(dpMapa(sigla.length() > 1 ? 11 : 13));
                float[] pos = pontoDirecao(i * 45.0, raioPx + dpMapa(11), cx, cy);
                float lx = Math.max(dpMapa(14), Math.min(getWidth() - dpMapa(14), pos[0]));
                float ly = Math.max(dpMapa(12), Math.min(getHeight() - dpMapa(4), pos[1] + dpMapa(5)));
                c.drawText(sigla, lx, ly, p);
            }
            p.setTextSize(dpMapa(11)); p.setColor(COR_CINZA);
            float[] posRaio = pontoDirecao(45, raioPx * 0.72f, cx, cy);
            c.drawText(raioKm + " km", posRaio[0], posRaio[1], p);

            // centro (rotulo desenhado por ULTIMO, com fundo: aviao
            // por cima apagava "Aeroporto de Guarulhos" na foto)
            String nomeCentroSeguro = centroNome == null ? "" : centroNome;
            String rotuloCentro = !temPosicao ? tr("sem posição","no position","sin posición")
                    : centroEhLugar ? (nomeCentroSeguro.length() > 22 ? nomeCentroSeguro.substring(0, 22) + "…" : nomeCentroSeguro)
                    : tr("você","you","tú");

            // Posicoes uma vez so por quadro, em buffers reusaveis.
            garantirBuffers(Math.max(64, avioes.size()));
            int nRadar = 0;
            float[] posTmp = new float[2];
            for (Aviao a : avioes) {
                xyEm(a, cx, cy, escala, posTmp);
                double distPx = Math.hypot(posTmp[0] - cx, posTmp[1] - cy);
                if (distPx > raioPx) continue;
                float limite = raioPx - dpMapa(11);
                if (distPx > limite && distPx > 0) {
                    posTmp[0] = cx + (float) ((posTmp[0] - cx) * limite / distPx);
                    posTmp[1] = cy + (float) ((posTmp[1] - cy) * limite / distPx);
                }
                bufAvioes[nRadar] = a;
                bufX[nRadar] = posTmp[0];
                bufY[nRadar] = posTmp[1];
                bufChave[nRadar] = a.chave();
                nRadar++;
            }
            for (int i = 0; i < nRadar; i++) {
                Aviao a = bufAvioes[i];
                boolean sel = a == selecionado;
                c.save();
                c.translate(bufX[i], bufY[i]);
                if (a.rumoExibido() >= 0)
                    c.rotate((float) (a.rumoExibido() - giroMapaGraus()));
                // Solo: cinza e pequeno; voando azul grande; militar laranja.
                float t = dpMapa(sel ? 11 : a.solo ? 6 : 8);
                triPath.rewind();
                triPath.moveTo(0, -t); triPath.lineTo(t * 0.7f, t);
                triPath.lineTo(0, t * 0.45f); triPath.lineTo(-t * 0.7f, t);
                triPath.close();
                // Selecionado na cor do próprio avião (2.29), sem
                // amarelo: azul voando, laranja militar, cinza solo.
                p.setColor(a.solo ? COR_SOLO
                        : a.militar ? COR_MIL : COR_CIVIL);
                c.drawPath(triPath, p);
                c.restore();
                if (sel) {
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(dpMapa(3));
                    p.setColor(a.solo ? COR_SOLO
                            : a.militar ? COR_MIL : COR_CIVIL);
                    c.drawCircle(bufX[i], bufY[i], dpMapa(16), p);
                    p.setStyle(Paint.Style.FILL);
                }
            }
            // Etiquetas: nome em todos que couber, sem linhazinha, sem
            // cobrir nome/triangulo/centro. Custo controlado (2.28):
            // chave/nome/largura pre-computados 1x, colisao em arrays
            // primitivos, teto adaptativo de tentativas no lotado
            // (selecionado + quem ja tinha nome + mais perto primeiro;
            // fisicamente so ~30 nomes cabem em 140 avioes) e layout
            // em cache por 450 ms entre quadros.
            {
                p.setTextSize(dpMapa(nRadar > 80 ? 7 : nRadar > 40 ? 8 : nRadar > 25 ? 9 : 10));
                int assinatura = nRadar * 31 + raioKm * 7 + idioma * 131
                        + getWidth() * 17 + getHeight()
                        + (selecionado == null ? 0 : selecionado.chave().hashCode());
                for (int i = 0; i < nRadar; i++) {
                    Aviao a = bufAvioes[i];
                    bufNome[i] = nomeVoo(a);
                    // "sem nome" (so tipo) nao vira etiqueta: so triangulo.
                    bufTemNome[i] = a == selecionado || nomeUtil(a.voo)
                            || nomeUtil(a.registro) || nomeUtil(a.idRegistro);
                    bufAtiva[i] = etiquetasAtivas.contains(bufChave[i]);
                    bufDesvioAntes[i] = etiquetaDesvio.getOrDefault(bufChave[i], -1);
                    bufLarguraNome[i] = p.measureText(bufNome[i]);
                    assinatura = assinatura * 31 + bufChave[i].hashCode();
                }
                long agoraMs = SystemClock.elapsedRealtime();
                double giroAgora = giroMapaGraus();
                boolean usarCache = agoraMs - etiquetasCalculadasEm < 250
                        && assinatura == assinaturaEtiquetas
                        && Math.abs(((giroAgora - giroEtiquetas + 540) % 360) - 180) < 3;
                float[][] desvios = {
                    {0, -13}, {0, 21}, {-28, -6}, {28, -6},
                    {-28, 14}, {28, 14}, {-16, -20}, {16, -20},
                    {-16, 28}, {16, 28}, {0, -25}, {0, 33},
                    {-38, -18}, {38, -18}, {-38, 24}, {38, 24}};
                if (usarCache) {
                    // So desenha onde o layout guardado mandou, acompanhando
                    // o triangulo. Sem recalcular colisao neste quadro.
                    for (int i = 0; i < nRadar; i++) {
                        if (!bufAtiva[i] || !bufTemNome[i]) continue;
                        int di = bufDesvioAntes[i];
                        float ex, ey;
                        if (di >= 0 && di < desvios.length) {
                            ex = bufX[i] + dpMapa((int) desvios[di][0]);
                            ey = bufY[i] + dpMapa((int) desvios[di][1]);
                        } else if (bufAvioes[i] == selecionado) {
                            ex = Math.max(bufLarguraNome[i] / 2 + dpMapa(3),
                                    Math.min(getWidth() - bufLarguraNome[i] / 2 - dpMapa(3), bufX[i]));
                            ey = Math.max(dpMapa(14), bufY[i] - dpMapa(13));
                        } else continue;
                        p.setColor(COR_FUNDO_NOME);
                        c.drawRoundRect(ex - bufLarguraNome[i] / 2 - dpMapa(2),
                                ey - dpMapa(12), ex + bufLarguraNome[i] / 2 + dpMapa(2),
                                ey + dpMapa(2), dpMapa(6), dpMapa(6), p);
                        p.setColor(bufAvioes[i] == selecionado ? COR_NOME_SEL : COR_NOME);
                        c.drawText(bufNome[i], ex, ey, p);
                    }
                } else {
                    etiquetasCalculadasEm = agoraMs;
                    assinaturaEtiquetas = assinatura;
                    giroEtiquetas = giroAgora;
                    for (int i = 0; i < nRadar; i++) bufOrdem[i] = i;
                    java.util.Arrays.sort(bufOrdem, 0, nRadar, (x, y) -> {
                        boolean sx = bufAvioes[x] == selecionado;
                        boolean sy = bufAvioes[y] == selecionado;
                        if (sx != sy) return sx ? -1 : 1;
                        if (bufAtiva[x] != bufAtiva[y]) return bufAtiva[x] ? -1 : 1;
                        return Double.compare(bufAvioes[x].distKm, bufAvioes[y].distKm);
                    });
                    // Reserva centro + rotulo e letras cardeais.
                    p.setTextSize(dpMapa(11));
                    float meiaLarguraCentro = p.measureText(rotuloCentro) / 2 + dpMapa(8);
                    int nOcupados = 0;
                    bufOcupados[nOcupados * 4] = cx - meiaLarguraCentro;
                    bufOcupados[nOcupados * 4 + 1] = cy - dpMapa(10);
                    bufOcupados[nOcupados * 4 + 2] = cx + meiaLarguraCentro;
                    bufOcupados[nOcupados * 4 + 3] = cy + dpMapa(26);
                    nOcupados++;
                    for (int li = 0; li < 8; li++) {
                        float[] posLetra = pontoDirecao(li * 45.0, raioPx + dpMapa(11), cx, cy);
                        bufOcupados[nOcupados * 4] = posLetra[0] - dpMapa(10);
                        bufOcupados[nOcupados * 4 + 1] = posLetra[1] - dpMapa(12);
                        bufOcupados[nOcupados * 4 + 2] = posLetra[0] + dpMapa(10);
                        bufOcupados[nOcupados * 4 + 3] = posLetra[1] + dpMapa(10);
                        nOcupados++;
                    }
                    for (int i = 0; i < nRadar; i++) {
                        bufTriangulos[i * 4] = bufX[i] - dpMapa(7);
                        bufTriangulos[i * 4 + 1] = bufY[i] - dpMapa(9);
                        bufTriangulos[i * 4 + 2] = bufX[i] + dpMapa(7);
                        bufTriangulos[i * 4 + 3] = bufY[i] + dpMapa(9);
                    }
                    p.setTextSize(dpMapa(nRadar > 80 ? 7 : nRadar > 40 ? 8 : nRadar > 25 ? 9 : 10));
                    float alturaNome = dpMapa(11);
                    // Teto adaptativo: tentar etiqueta de todo mundo em
                    // 300 avioes era quadratico; os que cabem de verdade
                    // estao entre selecionado/ativos/mais perto.
                    // Com cache+arrays primitivos, tentar todos ate
                    // 180 e barato; acima, amostra espalhada de 180.
                    int tetoTentativas = nRadar <= 180 ? nRadar : 180;
                    java.util.Set<String> etiquetasAgora = new java.util.HashSet<>();
                    for (int passada = 0; passada < 2; passada++) {
                    int tentativas = 0;
                    for (int oi = 0; oi < nRadar; oi++) {
                        int idx = bufOrdem[oi];
                        Aviao a = bufAvioes[idx];
                        if (etiquetasAgora.contains(bufChave[idx])) continue;
                        if (!bufTemNome[idx]) continue;
                        int desvioAntes = bufDesvioAntes[idx];
                        if (desvioAntes >= desvios.length) desvioAntes = -1;
                        if (passada == 0 && desvioAntes < 0 && a != selecionado)
                            continue;
                        if (passada == 1 && a != selecionado) {
                            // Teto espalhado: metade mais perto + amostra
                            // do resto. So mais perto excluía a periferia
                            // espaçada, onde o nome cabe (140 avioes
                            // caía pra 7 etiquetas).
                            int metade = tetoTentativas / 2;
                            int passo = Math.max(1, (nRadar - metade)
                                    / Math.max(1, tetoTentativas - metade));
                            boolean tentar = oi < metade
                                    || (oi - metade) % passo == 0;
                            if (!tentar || ++tentativas > tetoTentativas) continue;
                        }
                        float largura = bufLarguraNome[idx];
                        boolean colocou = false;
                        // Passada 0: so o lado de antes (estavel).
                        // Passada 1: todas, lado de antes primeiro.
                        // Selecionado ganha anel extra mais longe antes
                        // de qualquer fallback por cima dos outros.
                        int totalDesvios = desvios.length + (a == selecionado ? 8 : 0);
                        for (int tentativa = 0; tentativa < totalDesvios + 1; tentativa++) {
                            int di;
                            float dxDp, dyDp;
                            if (passada == 0) {
                                if (tentativa > 0) break;
                                di = desvioAntes;
                                if (di < 0) continue;
                                dxDp = desvios[di][0]; dyDp = desvios[di][1];
                            } else if (tentativa == 0 && desvioAntes >= 0) {
                                di = desvioAntes;
                                dxDp = desvios[di][0]; dyDp = desvios[di][1];
                            } else {
                                di = tentativa - (desvioAntes >= 0 ? 1 : 0);
                                if (di == desvioAntes) continue;
                                if (di < desvios.length) {
                                    dxDp = desvios[di][0]; dyDp = desvios[di][1];
                                } else {
                                    if (a != selecionado) continue;
                                    float[][] extra = {{0, -38}, {0, 46}, {-52, 0}, {52, 0},
                                            {-52, -30}, {52, -30}, {-52, 36}, {52, 36}};
                                    int ei = di - desvios.length;
                                    if (ei < 0 || ei >= extra.length) continue;
                                    dxDp = extra[ei][0]; dyDp = extra[ei][1];
                                }
                            }
                            float ex = bufX[idx] + dpMapa((int) dxDp);
                            float ey = bufY[idx] + dpMapa((int) dyDp);
                            // Margem extra no lotado: nome nao encosta
                            // no vizinho (2.32, centro dos 150 km).
                            int folga = nRadar > 80 ? 6 : nRadar > 40 ? 4 : 2;
                            float esq = ex - largura / 2 - dpMapa(folga);
                            float topo = ey - alturaNome - dpMapa(2);
                            float dir = ex + largura / 2 + dpMapa(folga);
                            float base = ey + dpMapa(3);
                            if (esq < dpMapa(2) || dir > getWidth() - dpMapa(2)
                                    || topo < dpMapa(2) || base > getHeight() - dpMapa(2))
                                continue;
                            boolean colide = false;
                            for (int o = 0; o < nOcupados && !colide; o++)
                                if (esq < bufOcupados[o * 4 + 2] && dir > bufOcupados[o * 4]
                                        && topo < bufOcupados[o * 4 + 3] && base > bufOcupados[o * 4 + 1])
                                    colide = true;
                            for (int ti = 0; ti < nRadar && !colide; ti++) {
                                if (ti == idx) continue;
                                if (esq < bufTriangulos[ti * 4 + 2] && dir > bufTriangulos[ti * 4]
                                        && topo < bufTriangulos[ti * 4 + 3] && base > bufTriangulos[ti * 4 + 1])
                                    colide = true;
                            }
                            if (colide) continue;
                            bufOcupados[nOcupados * 4] = esq;
                            bufOcupados[nOcupados * 4 + 1] = topo;
                            bufOcupados[nOcupados * 4 + 2] = dir;
                            bufOcupados[nOcupados * 4 + 3] = base;
                            nOcupados++;
                            if (di >= 0 && di < desvios.length)
                                etiquetaDesvio.put(bufChave[idx], di);
                            etiquetasAgora.add(bufChave[idx]);
                            p.setColor(COR_FUNDO_NOME);
                            c.drawRoundRect(esq, topo, dir, base,
                                    dpMapa(6), dpMapa(6), p);
                            p.setColor(a == selecionado ? COR_NOME_SEL : COR_NOME);
                            c.drawText(bufNome[idx], ex, ey, p);
                            colocou = true;
                            break;
                        }
                        if (!colocou && a == selecionado && passada == 1) {
                            float ex = Math.max(largura / 2 + dpMapa(3),
                                    Math.min(getWidth() - largura / 2 - dpMapa(3), bufX[idx]));
                            float ey = Math.max(dpMapa(14), bufY[idx] - dpMapa(13));
                            p.setColor(COR_FUNDO_CENTRO);
                            c.drawRoundRect(ex - largura / 2 - dpMapa(4), ey - dpMapa(12),
                                    ex + largura / 2 + dpMapa(4), ey + dpMapa(4),
                                    dpMapa(6), dpMapa(6), p);
                            p.setColor(COR_NOME_SEL);
                            c.drawText(bufNome[idx], ex, ey, p);
                            etiquetasAgora.add(bufChave[idx]);
                        }
                    }
                    }
                    etiquetasAtivas.clear();
                    etiquetasAtivas.addAll(etiquetasAgora);
                    if (etiquetaDesvio.size() > 400)
                        etiquetaDesvio.keySet().retainAll(etiquetasAgora);
                }
            }
            // Centro por cima de tudo, com fundo legivel.
            p.setStyle(Paint.Style.FILL);
            p.setTextSize(dpMapa(11)); p.setTextAlign(Paint.Align.CENTER);
            float larguraCentro = p.measureText(rotuloCentro);
            p.setColor(COR_FUNDO_CENTRO);
            c.drawRoundRect(cx - larguraCentro / 2 - dpMapa(6), cy + dpMapa(7),
                    cx + larguraCentro / 2 + dpMapa(6), cy + dpMapa(23),
                    dpMapa(7), dpMapa(7), p);
            p.setColor(COR_CENTRO);
            c.drawCircle(cx, cy, dpMapa(5), p);
            p.setColor(Color.WHITE);
            c.drawText(rotuloCentro, cx, cy + dpMapa(19), p);
            // Movimento contínuo entre buscas, mas não redesenhar o
            // radar fora da tela nem no meio da rolagem (engasgo).
            if (temPosicao && !pausado && !avioes.isEmpty()
                    && !rolandoAgora() && naTela(this))
                agendarQuadro();
            if (avioes.isEmpty()) {
                p.setColor(COR_VAZIO); p.setTextSize(dpMapa(14));
                String textoMapa;
                if (!temPosicao) textoMapa = tr("toque em 📍 Minha posição","tap 📍 My position","toca 📍 Mi posición");
                else if (!ultimoErro.isEmpty())
                    // Busca falhou: nunca dizer que não há avião; o
                    // certo é que não conseguiu buscar.
                    textoMapa = tr("não consegui buscar agora, vou tentar de novo","could not search now, will retry","no pude buscar ahora, reintentaré");
                else if (ultimaBuscaBoaEm == 0)
                    textoMapa = tr("buscando aviões…","searching planes…","buscando aviones…");
                else if (raioKm != raioUltimaBoa)
                    textoMapa = tr("ainda não consegui buscar esse raio","still could not search this radius","aún no pude buscar este radio");
                else textoMapa = tr("nenhum avião aqui agora","no plane here now","ningún avión aquí ahora");
                // Encolhe pra caber: texto vazio cortado dos dois
                // lados na foto de tela (frase maior que o radar).
                float tamVazio = dpMapa(14);
                p.setTextSize(tamVazio);
                float largVazio = p.measureText(textoMapa);
                float maxVazio = getWidth() - dpMapa(24);
                if (largVazio > maxVazio)
                    p.setTextSize(Math.max(dpMapa(10), tamVazio * maxVazio / largVazio));
                c.drawText(textoMapa, cx, cy - dpMapa(24), p);
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                float escala = (Math.min(cx, cy) - dpMapa(18)) / Math.max(1, raioKm);
                Aviao perto = null; double melhor = dpMapa(36);
                float raioPx = Math.min(cx, cy) - dpMapa(18);
                for (Aviao a : avioes) {
                    float[] pos = xy(a, cx, cy, escala);
                    if (Math.hypot(pos[0] - cx, pos[1] - cy) > raioPx) continue;
                    double d = Math.hypot(pos[0] - e.getX(), pos[1] - e.getY());
                    if (d < melhor) { melhor = d; perto = a; }
                }
                if (perto != null) {
                    selecionar(perto);
                    return true;
                }
            }
            return super.onTouchEvent(e);
        }
    }
}
