package br.edu.urna;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.cloud.FirestoreClient;
import com.google.cloud.firestore.*;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.geometry.*;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.stage.Stage;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

public class UrnaEducativaApplication extends Application {
    private static final String COLLECTION_CANDIDATES = "candidatos";
    private static final String COLLECTION_VOTES = "votos";
    private static final String ELECTION_ID = System.getProperty("urna.electionId", "simulacao-2026");
    private static final List<String> OFFICES = List.of(
        "Deputado Federal", "Deputado Estadual", "Senador", "Governador", "Presidente"
    );
    private static final Map<String,Integer> DIGITS = Map.of(
        "Deputado Federal",4, "Deputado Estadual",5, "Senador",3, "Governador",2, "Presidente",2
    );
    private static final String CREDENTIAL_FILE = "config/firebase-service-account.json";
    private static final ExecutorService IO = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "urna-firestore"); t.setDaemon(true); return t;
    });

    private Stage stage;
    private Firestore db;
    private String adminHashFile = "admin.auth";
    private final List<Map<String,Object>> ballot = new ArrayList<>();
    private final Set<String> senators = new HashSet<>();
    private String sessionId;
    private final String electionId = ELECTION_ID;
    private final List<String> flow = List.of("Deputado Federal","Deputado Estadual","Senador","Senador","Governador","Presidente");
    private int step;
    private String currentDigits = "";
    private boolean blankSelected;
    private List<Candidate> currentCandidates = List.of();
    // Referências da tela atual: evita reconstruir a Scene quando os candidatos chegam do Firestore.
    private Label ballotNumberLabel, ballotNameLabel, ballotPartyLabel, ballotHintLabel;
    private ImageView ballotPhotoView;
    private final List<Button> ballotLockedButtons = new ArrayList<>();
    private boolean candidatesLoaded;

    record Candidate(String id, String name, String party, String number, String office, String photo) {}

    @Override public void start(Stage primaryStage) {
        stage = primaryStage;
        stage.setTitle("Urna Educativa");
        stage.setMinWidth(900); stage.setMinHeight(650);
        stage.setOnCloseRequest(e -> IO.shutdown());
        showHome();
        connectFirebase();
    }

    private void connectFirebase() {
        Path p = Path.of(System.getProperty("urna.firebase.credentials", CREDENTIAL_FILE));
        if (!Files.exists(p)) {
            try {
                Path location = Path.of(UrnaEducativaApplication.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                Path appDir = Files.isDirectory(location) ? location : location.getParent();
                Path besideApp = appDir.resolve(CREDENTIAL_FILE);
                if (Files.exists(besideApp)) p = besideApp;
            } catch (Exception ignored) { }
        }
        if (!Files.exists(p)) {
            status("Firebase não conectado. Adicione " + CREDENTIAL_FILE + " para habilitar votação e cadastro.");
            return;
        }
        final Path credentialPath = p;
        IO.submit(() -> {
            try (InputStream in = Files.newInputStream(credentialPath)) {
                if (FirebaseApp.getApps().isEmpty()) {
                    FirebaseOptions options = FirebaseOptions.builder()
                        .setCredentials(GoogleCredentials.fromStream(in)).build();
                    FirebaseApp.initializeApp(options);
                }
                db = FirestoreClient.getFirestore();
                Platform.runLater(() -> status("Conectado ao Firestore • " + electionId));
            } catch (Exception ex) {
                Platform.runLater(() -> status("Falha ao conectar ao Firebase: " + message(ex)));
            }
        });
    }

    private void showHome() {
        VBox root = new VBox(22);
        root.setAlignment(Pos.CENTER); root.setPadding(new Insets(40));
        root.setStyle("-fx-background-color: linear-gradient(to bottom right,#17232e,#344653);");
        Label seal = new Label("BRASIL"); seal.setStyle("-fx-text-fill:#f4d35e;-fx-font-size:15px;-fx-font-weight:bold; -fx-letter-spacing:3px;");
        Label title = new Label("URNA EDUCATIVA"); title.setStyle("-fx-text-fill:white;-fx-font-size:38px;-fx-font-weight:900;");
        Label subtitle = new Label("SIMULAÇÃO DIDÁTICA DO PROCESSO ELEITORAL"); subtitle.setStyle("-fx-text-fill:#d5dde2;-fx-font-size:14px;");
        Button vote = bigButton("INICIAR VOTAÇÃO", "#16804a");
        Button results = bigButton("CONSULTAR RESULTADOS", "#23627e");
        Button admin = bigButton("ÁREA ADMINISTRATIVA", "#59636b");
        vote.setOnAction(e -> { if (requireDb()) startBallot(); });
        results.setOnAction(e -> { if (requireDb()) showResults(false); });
        admin.setOnAction(e -> adminLogin());
        Label st = new Label(db == null ? "Aguardando conexão com Firestore…" : "Conectado ao Firestore");
        st.setStyle("-fx-text-fill:#c5d0d7;-fx-font-size:12px;");
        root.getChildren().addAll(seal,title,subtitle,vote,results,admin,st);
        stage.setScene(new Scene(root,1000,720)); stage.show();
    }

    private void status(String text) {
        if (stage.getScene()!=null) {
            // Status remains visible in the home screen on the next refresh.
            stage.setTitle("Urna Educativa — " + text);
        }
    }
    private boolean requireDb() {
        if (db != null) return true;
        alert("Banco de dados indisponível", "A votação e a apuração foram bloqueadas porque o Firestore não está conectado.\n\n" +
            "Coloque o JSON de credenciais em config/firebase-service-account.json e reinicie.");
        return false;
    }
    private Button bigButton(String text, String color) {
        Button b = new Button(text); b.setPrefSize(370,58);
        b.setStyle("-fx-background-color:"+color+";-fx-text-fill:white;-fx-font-size:16px;-fx-font-weight:bold;-fx-background-radius:7;");
        return b;
    }

    private void startBallot() {
        sessionId=UUID.randomUUID().toString();
        step=0; ballot.clear(); senators.clear(); nextBallotStep();
    }

    private void nextBallotStep() {
        if (step >= flow.size()) { persistBallot(); return; }
        String office = flow.get(step);
        ballotLockedButtons.clear();
        currentDigits=""; blankSelected=false; currentCandidates=List.of();
        candidatesLoaded=false;
        showBallotScreen(office, "Carregando candidatos...");
        IO.submit(() -> {
            try {
                List<Candidate> list = loadCandidates(office);
                Platform.runLater(() -> {
                    currentCandidates=list;
                    candidatesLoaded=true;
                    ballotLockedButtons.forEach(b -> b.setDisable(false));
                    if (ballotHintLabel != null) ballotHintLabel.setText(
                        list.isEmpty() ? "Nenhum candidato cadastrado para este cargo. Você ainda pode votar em branco ou nulo."
                                       : "Digite o número do candidato e confira os dados.");
                    if (ballotNumberLabel != null)
                        updateCandidatePreview(ballotNumberLabel,ballotNameLabel,ballotPartyLabel,ballotPhotoView,office);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    if (ballotHintLabel != null) ballotHintLabel.setText("Falha ao carregar candidatos: " + message(ex));
                    alert("Erro", "Não foi possível carregar candidatos: "+message(ex));
                });
            }
        });
    }

    private void showBallotScreen(String office, String message) {
        BorderPane frame = new BorderPane();
        frame.setPadding(new Insets(22));
        frame.setStyle("-fx-background-color:#c9d0d3;");
        HBox header = new HBox(15); header.setAlignment(Pos.CENTER_LEFT);
        Label brand = new Label("JUSTIÇA ELEITORAL"); brand.setStyle("-fx-font-size:17px;-fx-font-weight:bold;-fx-text-fill:#24333d;");
        Label count = new Label("ETAPA "+(step+1)+" DE "+flow.size()); count.setStyle("-fx-font-size:13px;-fx-text-fill:#33444e;");
        Region spacer = new Region(); HBox.setHgrow(spacer,Priority.ALWAYS); header.getChildren().addAll(brand,spacer,count);
        frame.setTop(header);

        VBox body = new VBox(12); body.setAlignment(Pos.CENTER); body.setPadding(new Insets(20));
        body.setStyle("-fx-background-color:#f5f4ef;-fx-border-color:#626b70;-fx-border-width:7;-fx-background-radius:3;-fx-effect:dropshadow(gaussian,rgba(0,0,0,0.22),12,0,0,4);");
        Label instruction = new Label("SEU VOTO PARA"); instruction.setStyle("-fx-font-size:13px;-fx-text-fill:#3b454b;");
        Label officeLabel = new Label(office.toUpperCase()); officeLabel.setStyle("-fx-font-size:25px;-fx-font-weight:bold;-fx-text-fill:#20292e;");
        Label hint = new Label(message==null ? "Digite o número do candidato" : message);
        hint.setStyle("-fx-text-fill:#4c5a60;-fx-font-size:13px;");
        ballotHintLabel = hint;
        HBox display = new HBox(12); display.setAlignment(Pos.CENTER);
        Label number = new Label(currentDigits.isEmpty() ? " " : currentDigits);
        number.setMinWidth(250); number.setMinHeight(64); number.setAlignment(Pos.CENTER_LEFT);
        number.setStyle("-fx-background-color:white;-fx-border-color:#6d777c;-fx-border-width:2;-fx-padding:12 18;-fx-font-size:38px;-fx-font-family:monospace;");
        ballotNumberLabel = number;
        display.getChildren().addAll(new Label("NÚMERO:"),number);

        HBox candidateInfo = new HBox(15); candidateInfo.setAlignment(Pos.CENTER_LEFT); candidateInfo.setMinHeight(110);
        ImageView photo = new ImageView(); photo.setFitWidth(90); photo.setFitHeight(90); photo.setPreserveRatio(true);
        VBox details = new VBox(6);
        Label candidateName = new Label("Nome do candidato"); candidateName.setStyle("-fx-font-size:18px;-fx-font-weight:bold;");
        Label party = new Label("Partido"); party.setStyle("-fx-font-size:14px;");
        details.getChildren().addAll(candidateName,party); candidateInfo.getChildren().addAll(photo,details);
        ballotNameLabel=candidateName; ballotPartyLabel=party; ballotPhotoView=photo;
        updateCandidatePreview(number,candidateName,party,photo,office);

        GridPane keypad = new GridPane(); keypad.setAlignment(Pos.CENTER); keypad.setHgap(8); keypad.setVgap(8);
        ballotLockedButtons.clear();
        for(int n=1;n<=9;n++){final String digit=""+n; Button k=key(digit); k.setOnAction(e->{appendDigit(digit,office,number,candidateName,party,photo,hint);}); k.setDisable(!candidatesLoaded); ballotLockedButtons.add(k); keypad.add(k,(n-1)%3,(n-1)/3);}
        Button zero=key("0"); zero.setOnAction(e->{appendDigit("0",office,number,candidateName,party,photo,hint);}); zero.setDisable(!candidatesLoaded); ballotLockedButtons.add(zero); keypad.add(zero,1,3);
        Button correct=actionButton("CORRIGE","#d59b24");
        Button blank=actionButton("BRANCO","#586b75");
        Button confirm=actionButton("CONFIRMA","#16804a");
        blank.setDisable(!candidatesLoaded); confirm.setDisable(!candidatesLoaded);
        ballotLockedButtons.add(blank); ballotLockedButtons.add(confirm);
        correct.setOnAction(e->{currentDigits="";blankSelected=false;number.setText(" ");candidateName.setText("Nome do candidato");party.setText("Partido");photo.setImage(null);hint.setText("Digite o número do candidato");});
        blank.setOnAction(e->{currentDigits="";blankSelected=true;number.setText("BRANCO");candidateName.setText("VOTO EM BRANCO");party.setText("");photo.setImage(null);hint.setText("Confirme para registrar o voto em branco");});
        confirm.setOnAction(e->confirmBallotStep(office,hint));
        HBox actions=new HBox(10,correct,blank,confirm);actions.setAlignment(Pos.CENTER);
        Button cancel=actionButton("CANCELAR CÉDULA","#a33b36"); cancel.setOnAction(e->{
            Alert a=new Alert(Alert.AlertType.CONFIRMATION,"Cancelar toda a cédula? Nenhum voto será gravado.",ButtonType.YES,ButtonType.NO);
            a.showAndWait().filter(x->x==ButtonType.YES).ifPresent(x->{ballot.clear();showHome();});
        });
        body.getChildren().addAll(instruction,officeLabel,hint,display,candidateInfo,keypad,actions,cancel);
        frame.setCenter(body);
        Label footer=new Label("SIMULAÇÃO EDUCATIVA • NÃO É EQUIPAMENTO OFICIAL DO TSE");
        footer.setStyle("-fx-text-fill:#3e4c54;-fx-font-size:11px;"); BorderPane.setMargin(footer,new Insets(12,0,0,0)); frame.setBottom(footer);
        stage.setScene(new Scene(frame,1000,720));
    }

    private Button key(String value) {
        Button b=new Button(value);b.setPrefSize(88,58);b.setMinSize(88,58);b.setFocusTraversable(false);
        b.setStyle("-fx-background-color:#26343d;-fx-text-fill:white;-fx-font-size:25px;-fx-font-weight:bold;-fx-background-radius:4;-fx-border-color:#111a20;-fx-border-width:0 0 3 0;");
        return b;
    }
    private Button actionButton(String value,String color) {
        Button b=new Button(value);b.setPrefSize(145,48);
        b.setStyle("-fx-background-color:"+color+";-fx-text-fill:white;-fx-font-size:14px;-fx-font-weight:bold;");
        return b;
    }
    private void appendDigit(String digit,String office,Label number,Label name,Label party,ImageView photo,Label hint) {
        if(!candidatesLoaded) { hint.setText("Aguarde o carregamento dos candidatos."); return; }
        if(blankSelected) { hint.setText("Use CORRIGE antes de digitar um número."); return; }
        int max=DIGITS.get(office);
        if(currentDigits.length()>=max) { hint.setText("Este cargo aceita exatamente "+max+" dígitos."); return; }
        currentDigits+=digit; number.setText(currentDigits);
        updateCandidatePreview(number,name,party,photo,office);
        hint.setText(currentDigits.length()==max ? "Número completo. Confira os dados e confirme." : "Digite "+max+" dígitos.");
    }
    private void updateCandidatePreview(Label number,Label name,Label party,ImageView photo,String office) {
        Optional<Candidate> found=currentCandidates.stream().filter(c->c.office.equals(office)&&c.number.equals(currentDigits)).findFirst();
        if(currentDigits.isEmpty()||found.isEmpty()) {
            if(!currentDigits.isEmpty()&&currentDigits.length()==DIGITS.get(office)){name.setText("VOTO NULO");party.setText("Número não cadastrado");}
            else {name.setText("Nome do candidato");party.setText("Partido");}
            photo.setImage(null); return;
        }
        Candidate c=found.get();
        if(office.equals("Senador")&&senators.contains(c.id)){name.setText("CANDIDATO JÁ ESCOLHIDO");party.setText("Escolha outro candidato para a segunda vaga.");photo.setImage(null);return;}
        name.setText(c.name);party.setText(c.party);
        if(c.photo!=null&&!c.photo.isBlank()) try{photo.setImage(new Image(c.photo,true));}catch(Exception ignored){photo.setImage(null);}
    }

    private void confirmBallotStep(String office,Label hint) {
        if(!candidatesLoaded) { hint.setText("Aguarde o carregamento dos candidatos."); return; }
        if(blankSelected) {
            addBallotVote(office,"BRANCO",null);
            return;
        }
        int expected=DIGITS.get(office);
        if(currentDigits.length()!=expected) {hint.setText("Digite os "+expected+" dígitos ou selecione BRANCO.");return;}
        Optional<Candidate> found=currentCandidates.stream().filter(c->c.number.equals(currentDigits)).findFirst();
        if(found.isPresent()&&office.equals("Senador")&&senators.contains(found.get().id)) {
            hint.setText("Você já escolheu esse senador. Use CORRIGE e escolha outro.");return;
        }
        addBallotVote(office,found.isPresent()?"VALIDO":"NULO",found.orElse(null));
    }
    private void addBallotVote(String office,String type,Candidate c) {
        Map<String,Object> vote=new HashMap<>();
        vote.put("eleicaoId",electionId);vote.put("sessaoId",sessionId);vote.put("cargo",office);
        vote.put("vaga",office.equals("Senador")?(step==2?1:2):0);
        vote.put("tipo",type);vote.put("candidatoId",c==null?"":c.id);
        vote.put("candidatoNome",c==null?"":c.name);vote.put("numero",c==null?"":c.number);
        vote.put("criadoEm",System.currentTimeMillis());
        ballot.add(vote); if(c!=null&&office.equals("Senador"))senators.add(c.id);
        step++;nextBallotStep();
    }

    private void persistBallot() {
        status("Gravando cédula…");
        IO.submit(() -> {
            try {
                WriteBatch batch=db.batch();
                for(Map<String,Object> vote:ballot) batch.set(db.collection(COLLECTION_VOTES).document(),vote);
                batch.commit().get();
                Platform.runLater(()->{
                    Alert done=new Alert(Alert.AlertType.INFORMATION,"Voto concluído com sucesso. Obrigado!",ButtonType.OK);
                    done.setHeaderText("FIM");done.showAndWait();ballot.clear();showHome();
                });
            } catch(Exception ex) {
                Platform.runLater(()->alert("Falha ao gravar", "A cédula não foi confirmada no banco. Nenhum voto foi contabilizado como concluído.\n\n"+message(ex)));
            }
        });
    }

    private List<Candidate> loadCandidates(String office) throws Exception {
        QuerySnapshot snapshot=db.collection(COLLECTION_CANDIDATES).whereEqualTo("cargo",office).whereEqualTo("ativo",true).get().get();
        List<Candidate> result=new ArrayList<>();
        for(QueryDocumentSnapshot d:snapshot.getDocuments()) {
            result.add(new Candidate(d.getId(),safe(d.getString("nome")),safe(d.getString("partido")),
                safe(d.getString("numero")),safe(d.getString("cargo")),safe(d.getString("fotoUrl"))));
        }
        return result;
    }
    private String safe(String s){return s==null?"":s;}

    private void adminLogin() {
        TextInputDialog dialog=new TextInputDialog();
        dialog.setTitle("Área administrativa");dialog.setHeaderText("Autenticação administrativa");dialog.setContentText("Senha:");
        PasswordField password=new PasswordField();
        Dialog<String> d=new Dialog<>();d.setTitle("Área administrativa");
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK,ButtonType.CANCEL);
        d.getDialogPane().setContent(new VBox(8,new Label("Informe a senha administrativa:"),password));
        d.setResultConverter(bt->bt==ButtonType.OK?password.getText():null);
        d.showAndWait().ifPresent(this::verifyAdmin);
    }
    private void verifyAdmin(String password) {
        try {
            Path file=Path.of(adminHashFile);
            if(!Files.exists(file)) {
                String salt=Base64.getEncoder().encodeToString(randomBytes(16));
                String hash=derive(password.toCharArray(),Base64.getDecoder().decode(salt));
                Files.writeString(file,salt+":"+hash,StandardOpenOption.CREATE_NEW);
                alert("Senha configurada","Senha administrativa criada. Entre novamente para acessar o painel.");
                return;
            }
            String[] parts=Files.readString(file).trim().split(":",2);
            if(parts.length==2&&MessageDigest.isEqual(derive(password.toCharArray(),Base64.getDecoder().decode(parts[0])).getBytes(),parts[1].getBytes()))
                adminPanel();
            else alert("Acesso negado","Senha incorreta.");
        } catch(Exception ex){alert("Autenticação",message(ex));}
    }
    private byte[] randomBytes(int n){byte[] b=new byte[n];new SecureRandom().nextBytes(b);return b;}
    private String derive(char[] password,byte[] salt)throws Exception {
        PBEKeySpec spec=new PBEKeySpec(password,salt,210000,256);
        try{return HexFormat.of().formatHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());}
        finally{spec.clearPassword();}
    }

    private void adminPanel() {
        VBox root=page("PAINEL ADMINISTRATIVO","Gerenciamento da eleição e dos candidatos.");
        Button add=bigButton("CADASTRAR CANDIDATO","#16804a");
        Button list=bigButton("LISTAR CANDIDATOS","#23627e");
        Button back=bigButton("VOLTAR AO MENU","#59636b");
        add.setOnAction(e->candidateForm());list.setOnAction(e->listCandidates());back.setOnAction(e->showHome());
        root.getChildren().addAll(add,list,back);stage.setScene(new Scene(root,1000,720));
    }
    private VBox page(String title,String subtitle) {
        VBox v=new VBox(18);v.setAlignment(Pos.CENTER);v.setPadding(new Insets(30));v.setStyle("-fx-background-color:#edf1f3;");
        Label h=new Label(title);h.setStyle("-fx-font-size:27px;-fx-font-weight:bold;-fx-text-fill:#24333d;");
        Label s=new Label(subtitle);s.setStyle("-fx-text-fill:#53616a;");v.getChildren().addAll(h,s);return v;
    }

    private void candidateForm() {
        Dialog<ButtonType> dialog=new Dialog<>();dialog.setTitle("Cadastro de candidato");
        ButtonType save=new ButtonType("Salvar candidato",ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(save,ButtonType.CANCEL);
        GridPane g=new GridPane();g.setPadding(new Insets(18));g.setHgap(12);g.setVgap(12);
        TextField name=new TextField(),party=new TextField(),number=new TextField(),photo=new TextField();
        ComboBox<String> office=new ComboBox<>(FXCollections.observableArrayList(OFFICES));office.setValue(OFFICES.get(0));
        String[] labels={"Nome completo","Partido","Cargo","Número","URL da foto (opcional)"};
        Control[] controls={name,party,office,number,photo};
        for(int i=0;i<labels.length;i++){g.add(new Label(labels[i]),0,i);g.add(controls[i],1,i);GridPane.setHgrow(controls[i],Priority.ALWAYS);}
        Label limit=new Label("Deputado Federal: 4 dígitos");office.setOnAction(e->limit.setText(office.getValue()+": "+DIGITS.get(office.getValue())+" dígitos"));
        g.add(limit,1,5);dialog.getDialogPane().setContent(g);
        dialog.setResultConverter(bt->bt==save?bt:null);
        dialog.showAndWait().filter(x->x==save).ifPresent(x->{
            String n=name.getText().trim(),p=party.getText().trim(),num=number.getText().trim(),o=office.getValue(),url=photo.getText().trim();
            if(n.isEmpty()||p.isEmpty()){alert("Validação","Nome e partido são obrigatórios.");return;}
            if(!num.matches("\\d{"+DIGITS.get(o)+"}")){alert("Validação","O número de "+o+" deve ter exatamente "+DIGITS.get(o)+" dígitos.");return;}
            if(!url.isEmpty()&&!url.matches("https?://.+")){alert("Validação","A foto deve usar uma URL http ou https.");return;}
            IO.submit(()->{
                try {
                    QuerySnapshot existing=db.collection(COLLECTION_CANDIDATES).whereEqualTo("cargo",o).whereEqualTo("numero",num).get().get();
                    if(!existing.isEmpty()){Platform.runLater(()->alert("Cadastro","Já existe candidato com esse número neste cargo."));return;}
                    Map<String,Object> data=new HashMap<>();data.put("nome",n);data.put("partido",p);data.put("cargo",o);data.put("numero",num);data.put("fotoUrl",url);data.put("ativo",true);
                    db.collection(COLLECTION_CANDIDATES).add(data).get();
                    Platform.runLater(()->alert("Cadastro","Candidato cadastrado com sucesso."));
                }catch(Exception ex){Platform.runLater(()->alert("Cadastro",message(ex)));}
            });
        });
    }

    private void listCandidates() {
        IO.submit(()->{
            try {
                QuerySnapshot snap=db.collection(COLLECTION_CANDIDATES).get().get();
                StringBuilder text=new StringBuilder();
                for(QueryDocumentSnapshot d:snap.getDocuments()) text.append(d.getString("cargo")).append(" | ")
                    .append(d.getString("numero")).append(" | ").append(d.getString("nome")).append(" | ")
                    .append(d.getString("partido")).append(" | ativo=").append(d.getBoolean("ativo")).append("\n");
                Platform.runLater(()->{
                    TextArea area=new TextArea(text.toString());area.setEditable(false);area.setPrefSize(750,500);
                    VBox root=page("CANDIDATOS CADASTRADOS","Registros encontrados no Firestore.");root.getChildren().addAll(area,bigButton("VOLTAR","#59636b"));
                    ((Button)root.getChildren().get(root.getChildren().size()-1)).setOnAction(e->adminPanel());
                    stage.setScene(new Scene(root,1000,720));
                });
            }catch(Exception ex){Platform.runLater(()->alert("Candidatos",message(ex)));}
        });
    }

    private void showResults(boolean ignored) {
        IO.submit(()->{
            try {
                QuerySnapshot snapshot=db.collection(COLLECTION_VOTES).whereEqualTo("eleicaoId",electionId).get().get();
                Map<String,Candidate> candidates=new HashMap<>();
                QuerySnapshot all=db.collection(COLLECTION_CANDIDATES).get().get();
                for(QueryDocumentSnapshot d:all.getDocuments()) candidates.put(d.getId(),new Candidate(d.getId(),safe(d.getString("nome")),safe(d.getString("partido")),safe(d.getString("numero")),safe(d.getString("cargo")),safe(d.getString("fotoUrl"))));
                Map<String,List<QueryDocumentSnapshot>> byOffice=snapshot.getDocuments().stream().collect(Collectors.groupingBy(d->safe(d.getString("cargo"))));
                StringBuilder out=new StringBuilder("ELEIÇÃO: ").append(electionId).append("\nCÉDULAS REGISTRADAS: ")
                    .append(snapshot.getDocuments().stream().map(d->d.getString("sessaoId")).distinct().count()).append("\n");
                for(String office:OFFICES) {
                    List<QueryDocumentSnapshot> votes=byOffice.getOrDefault(office,List.of());
                    out.append("\n").append("═".repeat(58)).append("\n").append(office.toUpperCase()).append("\n");
                    if(office.equals("Senador")) {
                        for(int seat=1;seat<=2;seat++) {
                            final int seatNumber=seat;
                            appendResultBlock(out,votes.stream().filter(v->Objects.equals(v.getLong("vaga"),(long)seatNumber)).toList(),candidates,"VAGA "+seatNumber);
                        }
                    } else appendResultBlock(out,votes,candidates,"");
                }
                Platform.runLater(()->{
                    VBox root=page("RESULTADOS DA APURAÇÃO","Apuração da eleição • "+electionId+" • consulta pública");
                    root.setAlignment(Pos.TOP_CENTER);
                    ScrollPane scroll=new ScrollPane();
                    VBox sections=new VBox(18); sections.setPadding(new Insets(12,24,18,24));
                    sections.setFillWidth(true);
                    long ballots=snapshot.getDocuments().stream().map(d->d.getString("sessaoId")).filter(Objects::nonNull).distinct().count();
                    Label totalLabel=new Label("CÉDULAS CONCLUÍDAS: "+ballots);
                    totalLabel.setStyle("-fx-font-size:14px;-fx-font-weight:bold;-fx-text-fill:#53616a;");
                    sections.getChildren().add(totalLabel);
                    for(String office:OFFICES) {
                        List<QueryDocumentSnapshot> officeVotes=byOffice.getOrDefault(office,List.of());
                        if(office.equals("Senador")) {
                            for(int seat=1;seat<=2;seat++) {
                                final int seatNumber=seat;
                                sections.getChildren().add(buildResultsSection("SENADOR • VAGA "+seatNumber,
                                    officeVotes.stream().filter(v->Objects.equals(v.getLong("vaga"),(long)seatNumber)).toList(),
                                    all.getDocuments(),candidates,office));
                            }
                        } else sections.getChildren().add(buildResultsSection(office.toUpperCase(),officeVotes,
                            all.getDocuments(),candidates,office));
                    }
                    scroll.setContent(sections);scroll.setFitToWidth(true);VBox.setVgrow(scroll,Priority.ALWAYS);
                    Button back=bigButton("VOLTAR AO MENU","#59636b");back.setOnAction(e->showHome());
                    root.getChildren().addAll(scroll,back);
                    stage.setScene(new Scene(root,1100,760));
                });
            }catch(Exception ex){Platform.runLater(()->alert("Resultados",message(ex)));}
        });
    }

    private VBox buildResultsSection(String title,List<QueryDocumentSnapshot> votes,
                                     List<QueryDocumentSnapshot> candidateDocs,
                                     Map<String,Candidate> candidates,String office) {
        VBox section=new VBox(10);
        section.setPadding(new Insets(16));
        section.setStyle("-fx-background-color:white;-fx-background-radius:12;-fx-border-color:#e2e5e8;-fx-border-radius:12;");
        Label heading=new Label(title);
        heading.setStyle("-fx-font-size:20px;-fx-font-weight:900;-fx-text-fill:#26313d;");
        long blank=votes.stream().filter(v->"BRANCO".equals(v.getString("tipo"))).count();
        long nul=votes.stream().filter(v->"NULO".equals(v.getString("tipo"))).count();
        Map<String,Long> counts=votes.stream().filter(v->"VALIDO".equals(v.getString("tipo")))
            .collect(Collectors.groupingBy(v->safe(v.getString("candidatoId")),Collectors.counting()));
        long valid=counts.values().stream().mapToLong(Long::longValue).sum();
        Label summary=new Label(String.format(Locale.forLanguageTag("pt-BR"),
            "Votos válidos: %,d     Brancos: %,d     Nulos: %,d",valid,blank,nul));
        summary.setStyle("-fx-font-size:13px;-fx-text-fill:#596574;");
        section.getChildren().addAll(heading,summary);
        List<Candidate> list=candidateDocs.stream()
            .filter(d->office.equals(safe(d.getString("cargo"))))
            .map(d->candidates.get(d.getId())).filter(Objects::nonNull)
            .sorted(Comparator.comparingLong((Candidate c)->counts.getOrDefault(c.id,0L)).reversed()
                .thenComparing(c->c.name,String.CASE_INSENSITIVE_ORDER)).toList();
        if(list.isEmpty()) {
            Label empty=new Label("Nenhum candidato cadastrado para este cargo.");
            empty.setStyle("-fx-text-fill:#7a838c;");section.getChildren().add(empty);
        }
        int position=0;
        for(Candidate c:list) {
            long votesFor=counts.getOrDefault(c.id,0L);
            double percent=valid==0?0.0:(votesFor*100.0/valid);
            HBox row=new HBox(14);row.setAlignment(Pos.CENTER_LEFT);row.setPadding(new Insets(10,4,10,4));
            row.setStyle("-fx-border-color:transparent transparent #edf0f2 transparent;");
            ImageView avatar=new ImageView();avatar.setFitWidth(68);avatar.setFitHeight(68);avatar.setPreserveRatio(true);
            if(c.photo!=null&&!c.photo.isBlank()) try{avatar.setImage(new Image(c.photo,true));}catch(Exception ignored){}
            StackPane photoFrame=new StackPane(avatar);photoFrame.setMinSize(72,72);photoFrame.setMaxSize(72,72);
            photoFrame.setStyle("-fx-background-color:#f1f3f5;-fx-background-radius:36;");
            VBox identity=new VBox(4);
            Label party=new Label(c.party+" — "+c.number);party.setStyle("-fx-font-size:12px;-fx-font-weight:bold;-fx-text-fill:#596574;");
            Label name=new Label(c.name.toUpperCase());name.setStyle("-fx-font-size:17px;-fx-font-weight:900;-fx-text-fill:#26313d;");
            identity.getChildren().addAll(party,name);HBox.setHgrow(identity,Priority.ALWAYS);
            VBox stats=new VBox(2);stats.setAlignment(Pos.CENTER_RIGHT);
            Label pct=new Label(String.format(Locale.forLanguageTag("pt-BR"),"%.2f%%",percent));
            pct.setStyle("-fx-font-size:28px;-fx-font-weight:900;-fx-text-fill:#e8ad00;");
            Label qty=new Label(String.format(Locale.forLanguageTag("pt-BR"),"%,d votos",votesFor));
            qty.setStyle("-fx-font-size:13px;-fx-text-fill:#596574;");
            stats.getChildren().addAll(pct,qty);
            row.getChildren().addAll(new Label(String.format("%02d",++position)),photoFrame,identity,stats);
            section.getChildren().add(row);
            ProgressBar bar=new ProgressBar(valid==0?0:percent/100.0);bar.setMaxWidth(Double.MAX_VALUE);bar.setPrefHeight(8);
            section.getChildren().add(bar);
        }
        return section;
    }

    private void appendResultBlock(StringBuilder out,List<QueryDocumentSnapshot> votes,Map<String,Candidate> candidates,String label) {
        long blank=votes.stream().filter(v->"BRANCO".equals(v.getString("tipo"))).count();
        long nul=votes.stream().filter(v->"NULO".equals(v.getString("tipo"))).count();
        Map<String,Long> valid=votes.stream().filter(v->"VALIDO".equals(v.getString("tipo")))
            .collect(Collectors.groupingBy(v->safe(v.getString("candidatoId")),Collectors.counting()));
        long total=valid.values().stream().mapToLong(Long::longValue).sum();
        out.append(label.isEmpty()?"":label+"\n").append("Votos válidos: ").append(total)
            .append(" | Brancos: ").append(blank).append(" | Nulos: ").append(nul).append("\n");
        valid.entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed()).forEach(e->{
            Candidate c=candidates.get(e.getKey());
            if(c!=null) out.append(String.format(Locale.forLanguageTag("pt-BR"),"%s - %s (%s): %d votos (%.2f%%)%n",
                c.number,c.name,c.party,e.getValue(),total==0?0:e.getValue()*100.0/total));
        });
    }

    private String message(Throwable e) {
        Throwable t=e;while(t.getCause()!=null)t=t.getCause();
        return t.getMessage()==null?t.getClass().getSimpleName():t.getMessage();
    }
    private void alert(String title,String content) {
        Alert a=new Alert(Alert.AlertType.INFORMATION);a.setTitle(title);a.setHeaderText(null);a.setContentText(content);a.showAndWait();
    }
    @Override public void stop(){IO.shutdownNow();}
}
