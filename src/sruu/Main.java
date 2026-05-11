package sruu;

import jade.core.ProfileImpl;
import jade.core.Runtime;
import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;
import jade.wrapper.ControllerException;
import jade.wrapper.StaleProxyException;
import sruu.agents.AmbulanceAgent;
import sruu.agents.DispatcherAgent;
import sruu.agents.FireTruckAgent;
import sruu.agents.IncidentLoggerAgent;
import sruu.agents.MedicalCoordinatorAgent;
import sruu.agents.PoliceUnitAgent;
import sruu.agents.SensorAgent;
import sruu.agents.TrafficControllerAgent;
import sruu.model.IncidentType;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class Main {
    // Point d'entree de l'application et lancement des agents du scenario.
    public static void main(String[] args) throws StaleProxyException {
        Runtime runtime = Runtime.instance();
        ProfileImpl profile = new ProfileImpl();
        boolean gui = args.length == 0 || !"nogui".equalsIgnoreCase(args[0]);
        profile.setParameter(ProfileImpl.GUI, Boolean.toString(gui));
        AgentContainer container = runtime.createMainContainer(profile);

        creerAgent(container, "logger", IncidentLoggerAgent.class);
        creerAgent(container, "dispatcher", DispatcherAgent.class);
        creerAgent(container, "traffic", TrafficControllerAgent.class);
        creerAgent(container, "medical-coordinator", MedicalCoordinatorAgent.class);

        creerAgent(container, "ambulance-1", AmbulanceAgent.class, 2, 2, 1.8);
        creerAgent(container, "ambulance-2", AmbulanceAgent.class, 12, 3, 1.6);

        creerAgent(container, "firetruck-1", FireTruckAgent.class, 2, 12, 0.9);

        creerAgent(container, "firetruck-2", FireTruckAgent.class, 14, 12, 1.6);
        creerAgent(container, "police-1", PoliceUnitAgent.class, 8, 8, 1.9);
        creerAgent(container, "police-2", PoliceUnitAgent.class, 10, 14, 1.8);

        // Scenario 1: simultaneous FIRE + MEDICAL.
        creerAgent(container, "sensor-medical", SensorAgent.class, 6, 6, IncidentType.MEDICAL.name(), 4, 2_000L);
        creerAgent(container, "sensor-fire-a", SensorAgent.class, 20, 12, IncidentType.FIRE.name(), 1, 2_000L);

        // Scenario 2: reassignment should become visible.
        // firetruck-1 is the only free fire unit at first, but firetruck-2 becomes available later
        // and should be selected as the better unit before firetruck-1 reaches the site.
        creerAgent(container, "sensor-fire-reassign", SensorAgent.class, 17, 12, IncidentType.FIRE.name(), 1, 4_000L);

        // Scenario 3: guaranteed ABORT.
        // After the first two fires, firetruck-2 has little water left. This severe fire should trigger
        // an ABORT and force the dispatcher to relaunch the auction and reassign the mission.
        creerAgent(container, "sensor-fire-abort", SensorAgent.class, 18, 11, IncidentType.FIRE.name(), 4, 13_500L);

        if (!gui) {
            ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "sruu-shutdown");
                thread.setDaemon(true);
                return thread;
            });
            scheduler.schedule(() -> {
                try {
                    container.getPlatformController().kill();
                } catch (ControllerException e) {
                    throw new RuntimeException(e);
                } finally {
                    scheduler.shutdown();
                }
            }, 55, TimeUnit.SECONDS);
        }
    }

    // Cree un agent JADE puis le demarre dans le conteneur principal.
    private static void creerAgent(AgentContainer container, String name, Class<?> agentClass, Object... args)
            throws StaleProxyException {
        AgentController controller = container.createNewAgent(name, agentClass.getName(), args);
        controller.start();
    }
}
