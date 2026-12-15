package bms.player.beatoraja.launcher;

import bms.player.beatoraja.external.DesktopActions;
import java.net.URL;
import java.util.*;
import java.util.logging.Logger;

import bms.player.beatoraja.IRConfig;
import bms.player.beatoraja.PlayerConfig;
import bms.player.beatoraja.ir.IRConnectionManager;
import bms.player.beatoraja.launcher.PlayConfigurationView.OptionListCell;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;

public class IRConfigurationView implements Initializable {
	
	@FXML
	private Button primarybutton;
	@FXML
	private ComboBox<String> irname;
	@FXML
	private Hyperlink irhome;
	@FXML
	private TextField iruserid;
	@FXML
	private PasswordField irpassword;
	@FXML
	private ComboBox<Integer> irsend;
	@FXML
	private CheckBox importrival;
	@FXML
	private CheckBox importscore;
	@FXML
	private CheckBox syncReviewLevel;
	@FXML
	private CheckBox syncFavorite;
	
	private Map<String, IRConfig> irmap = new LinkedHashMap<String, IRConfig>();
	
	private String primary;
	
	private IRConfig currentir;
	
	private PlayerConfig player;

	private void initComboBox(ComboBox<Integer> combo, final String[] values) {
		combo.setCellFactory((param) -> new OptionListCell(values));
		combo.setButtonCell(new OptionListCell(values));
		for (int i = 0; i < values.length; i++) {
			combo.getItems().add(i);
		}
	}
	public void initialize(URL arg0, ResourceBundle arg1) {
		initComboBox(irsend, new String[] { arg1.getString("IR_SEND_ALWAYS"), arg1.getString("IR_SEND_FINISH"), arg1.getString("IR_SEND_UPDATE")});
		irname.getItems().setAll(IRConnectionManager.getAllAvailableIRConnectionName());
	}
	
    public void update(PlayerConfig player) {
    	this.player = player;
		currentir = null;
		irmap.clear();
    	
		for(IRConfig ir : player.getIrconfig()) {
			if(ir != null && ir.getIrname() != null && !ir.getIrname().isBlank()) {
				irmap.put(ir.getIrname(), ir);
			}
		}
    	    	
		primary = player.getIrconfig().length > 0 && player.getIrconfig()[0] != null
				? player.getIrconfig()[0].getIrname() : null;
		String selected = primary;
		if(!irname.getItems().contains(selected)) {
			if (irname.getItems().size() == 0) {
				selected = null;
			} else {
				selected = irname.getItems().get(0);
			}
			if(primary == null || primary.isBlank()) {
				primary = selected;
			}
		}
		irname.setValue(selected);
		updateIRConnection();

    }

    public void commit() {
		updateIRConnection();
		
		Set<String> loadedNames = new LinkedHashSet<String>(irname.getItems());
		List<IRConfig> irlist = new ArrayList<IRConfig>();
		
		for(Map.Entry<String, IRConfig> entry : irmap.entrySet()) {
			String s = entry.getKey();
			IRConfig ir = entry.getValue();
			if(s == null || s.isBlank() || ir == null) {
				continue;
			}
			// Loaded IRs follow explicit UI editing (clearing userid removes the account);
			// unloaded/disabled IRs are preserved intact so toggling plugins never wipes credentials.
			if(!loadedNames.contains(s) || ir.getUserid().length() > 0) {
				if(s.equals(primary)) {
					irlist.add(0, ir);
				} else {
					irlist.add(ir);
				}
			}
		}
		
		player.setIrconfig(irlist.toArray(new IRConfig[irlist.size()]));
    }
    
	@FXML
	public void setPrimary() {
		primary = irname.getValue();
		updateIRConnection();
	}

	@FXML
	public void updateIRConnection() {
		if(currentir != null) {
			currentir.setUserid(iruserid.getText());
			currentir.setPassword(irpassword.getText());
			currentir.setIrsend(irsend.getValue());
			currentir.setImportscore(importscore.isSelected());
			currentir.setImportrival(importrival.isSelected());
			currentir.setSyncReviewLevel(syncReviewLevel.isSelected());
			currentir.setSyncFavorite(syncFavorite.isSelected());
		}

		String selected = irname.getValue();
		syncReviewLevel.setDisable(selected == null || !selected.equals(primary));
		syncFavorite.setDisable(selected == null || !selected.equals(primary));
		
		if(selected == null || selected.isBlank()) {
			currentir = null;
			irhome.setText("");
			irhome.setOnAction(null);
			iruserid.setText("");
			irpassword.setText("");
			irsend.setValue(IRConfig.IR_SEND_ALWAYS);
			importscore.setSelected(false);
			importrival.setSelected(false);
			syncReviewLevel.setSelected(false);
			syncFavorite.setSelected(false);
			primarybutton.setVisible(false);
			return;
		}

		String homeurl = IRConnectionManager.getHomeURL(selected);
		irhome.setText(homeurl);
		irhome.setOnAction(event -> DesktopActions.openUri(homeurl));
		
		if(!irmap.containsKey(selected)) {
			IRConfig ir = new IRConfig();
			ir.setIrname(selected);
			irmap.put(selected, ir);
		}
		currentir = irmap.get(selected);
		iruserid.setText(currentir.getUserid());
		irpassword.setText(currentir.getPassword());
		irsend.setValue(currentir.getIrsend());
		importscore.setSelected(currentir.isImportscore());
		importrival.setSelected(currentir.isImportrival());
		syncReviewLevel.setSelected(currentir.isSyncReviewLevel());
		syncFavorite.setSelected(currentir.isSyncFavorite());

		primarybutton.setVisible(selected != null && !selected.equals(primary));
	}
}
